package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Consumer;

/**
 * Owns the bridge-side lifecycle of immutable section-source admission.
 *
 * <p>This is deliberately separate from visibility and world publication. A
 * frustum answers which sections Minecraft currently draws; a source ticket
 * answers which immutable source a worker may own. A block mutation is a
 * producer fact, so its ticket remains in the admission-retention target even
 * if the frustum moves before the source worker completes. World retirement is
 * handled by the publication coordinator, which rejects a late terminal
 * snapshot before it can reach the renderer.</p>
 *
 * <p>The owner has no renderer port and no Minecraft world object. It owns
 * only bounded bridge handoffs: refresh generations, compiler inbox, async
 * source pipeline, and the immutable admission ticket. This makes their
 * ordering contract independently testable.</p>
 */
final class MinecraftSourceAdmissionOwner<T> {
    private static final int MAX_SOURCE_DIRTY_REQUESTS_PER_FRAME = 16;
    private final PendingSectionRefreshes<T> pendingRefreshes = new PendingSectionRefreshes<>();
    private final CompiledSectionSnapshotInbox compiledInbox = new CompiledSectionSnapshotInbox();
    private final ChunkSectionExtractor extractor;
    private final AsyncRtSectionSnapshotPipeline asyncPipeline;
    private final AtomicReference<Set<SectionKey>> admissionTicket = new AtomicReference<>(Set.of());
    private final AtomicLong lastImmutableSourceRequestFrame = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong nextRecoveryDiagnosticNanos = new AtomicLong();
    private final AtomicLong sourceLifecycleGeneration = new AtomicLong(1L);
    private final ConcurrentHashMap<ChunkKey, Long> chunkSourceGenerations = new ConcurrentHashMap<>();
    private final PackedSectionMembership.Builder retentionTargetBuilder =
            PackedSectionMembership.builder(16);

    private PackedSectionMembership retentionExtractionIdentity = PackedSectionMembership.empty();
    private Set<SectionKey> retentionPendingIdentity = Set.of();
    private PackedSectionMembership retentionTarget = PackedSectionMembership.empty();

    MinecraftSourceAdmissionOwner(ChunkSectionExtractor extractor) {
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        asyncPipeline = new AsyncRtSectionSnapshotPipeline(this.extractor);
    }

    Set<SectionKey> admissionTicket() {
        return admissionTicket.get();
    }

    void replaceAdmissionTicket(Set<SectionKey> next) {
        admissionTicket.set(immutableOrderedSet(next, "next"));
    }

    /** Claims one immutable-source dirtying pass for a renderer frame. */
    boolean claimImmutableSourceRequestFrame(long frameSequence) {
        long observed = lastImmutableSourceRequestFrame.get();
        return observed != frameSequence
                && lastImmutableSourceRequestFrame.compareAndSet(observed, frameSequence);
    }

    /** Bounds source-recovery diagnostics without coupling that policy to hook dispatch. */
    boolean claimRecoveryDiagnosticWindow(long nowNanos) {
        long next = nextRecoveryDiagnosticNanos.get();
        return nowNanos >= next
                && nextRecoveryDiagnosticNanos.compareAndSet(next, nowNanos + 1_000_000_000L);
    }

    boolean shouldAcceptCompilerSnapshot(SectionKey key) {
        return admissionTicket().contains(Objects.requireNonNull(key, "key"));
    }

    /** Acquires the immutable lifetime proof that a compiler worker must return with its payload. */
    synchronized CompilerSourceLease acquireCompilerSourceLease(SectionKey key) {
        SectionKey checked = Objects.requireNonNull(key, "key");
        return new CompilerSourceLease(
                sourceLifecycleGeneration.get(),
                chunkSourceGenerations.getOrDefault(checked.chunkKey(), 0L)
        );
    }

    /**
     * Conditionally transfers a compiler payload only if its world/resource/chunk source lifetime
     * is still current. Admission membership alone is insufficient because the same coordinate can
     * leave, reload, and re-enter while an old compiler worker is still running.
     */
    synchronized boolean publishCompilerSnapshot(SectionVoxelSnapshot snapshot, CompilerSourceLease lease) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(lease, "lease");
        if (sourceLifecycleGeneration.get() != lease.lifecycleGeneration()
                || chunkSourceGenerations.getOrDefault(snapshot.key().chunkKey(), 0L)
                != lease.chunkGeneration()) {
            return false;
        }
        return compiledInbox.publish(snapshot, admissionTicket());
    }

    boolean hasPendingCompilerSnapshot(SectionKey key) {
        return compiledInbox.hasPendingSnapshot(Objects.requireNonNull(key, "key"));
    }

    int pendingCompilerSnapshots() {
        return compiledInbox.pendingSnapshots();
    }

    CompiledSectionSnapshotInbox.DrainResult drainCompilerSnapshots(
            Set<SectionKey> acceptedKeys,
            int maxAccepted
    ) {
        return compiledInbox.drain(Objects.requireNonNull(acceptedKeys, "acceptedKeys"), maxAccepted);
    }

    PendingSectionRefreshes<T> pendingRefreshes() {
        return pendingRefreshes;
    }

    AsyncRtSectionSnapshotPipeline asyncPipeline() {
        return asyncPipeline;
    }

    /**
     * Admits one CFR-provided immutable region. The result deliberately does
     * not expose the pending queue: callers can record observability data, but
     * only this owner may consume or restore a producer generation.
     */
    SourceAdmissionResult admitExistingRegion(
            SectionKey key,
            BlockAndTintGetter region,
            boolean playerChanged
    ) {
        Objects.requireNonNull(key, "key");
        if (region == null) {
            return SourceAdmissionResult.retry(key, 0, 0L);
        }
        int pendingSourceFlags = pendingRefreshes.sourceFlagsFor(key);
        long mutationGeneration = pendingRefreshes.mutationGenerationFor(key);
        boolean mutationTicketPresent = mutationGeneration > 0L;
        if (!immutableSourceRequiredForCurrentTarget(
                mutationTicketPresent,
                shouldAcceptCompilerSnapshot(key)
        )) {
            return SourceAdmissionResult.notRequired(key, pendingSourceFlags, mutationGeneration);
        }
        boolean authoritativeRefreshTicketPresent = playerChanged || pendingSourceFlags != 0;
        if (playerChanged && !mutationTicketPresent) {
            return SourceAdmissionResult.retry(key, pendingSourceFlags, mutationGeneration);
        }
        if (!immutableSourceTicketPermitsAdmission(
                authoritativeRefreshTicketPresent,
                admissionTicket().contains(key)
        )) {
            return SourceAdmissionResult.retry(key, pendingSourceFlags, mutationGeneration);
        }
        if (shouldReuseCurrentImmutableSource(
                authoritativeRefreshTicketPresent,
                asyncPipeline.hasCurrentSource(key)
        )) {
            return SourceAdmissionResult.acceptedWithoutSubmission(
                    key,
                    pendingSourceFlags,
                    mutationGeneration
            );
        }
        int sourceFlags = authoritativeRefreshTicketPresent
                ? pendingSourceFlags | (playerChanged ? SceneUpdateBatch.sourceFlagsForBlockMutation() : 0)
                : SceneUpdateBatch.sourceFlagsForChunkStreaming();
        AsyncRtSectionSnapshotPipeline.SourceAdmission submission = asyncPipeline.submitExistingRegion(
                key,
                region,
                sourceFlags,
                mutationTicketPresent ? mutationGeneration : 0L
        );
        if (submission.accepted() && authoritativeRefreshTicketPresent) {
            if (mutationTicketPresent) {
                pendingRefreshes.removeMutationCoveredBy(key, submission.mutationGeneration());
            } else {
                pendingRefreshes.remove(key);
            }
        }
        return SourceAdmissionResult.fromSubmission(key, sourceFlags, mutationGeneration, submission);
    }

    /**
     * Captures one compiler-owned immutable region under the same ticket that
     * governs LevelExtractor admission. The optional observer runs before the
     * inbox handoff so trace diagnostics bind to the exact payload that is
     * made visible to the renderer worker.
     */
    CompilerCaptureResult captureCompiledRegion(
            SectionKey key,
            RenderSectionRegion region,
            SectionPos sectionPos,
            Consumer<SectionVoxelSnapshot> beforePublication
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(sectionPos, "sectionPos");
        if (key.x() != sectionPos.x() || key.y() != sectionPos.y() || key.z() != sectionPos.z()) {
            throw new IllegalArgumentException("compiler source key must match section position");
        }
        Set<SectionKey> initialTicket = admissionTicket();
        CompilerSourceLease sourceLease = acquireCompilerSourceLease(key);
        if (!shouldAcceptCompilerSnapshot(key) || asyncPipeline.hasCurrentSource(key)) {
            return CompilerCaptureResult.notCaptured(key, initialTicket);
        }
        long startedNanos = System.nanoTime();
        SectionVoxelSnapshot snapshot = extractor.extractCompiledSection(region, sectionPos);
        if (beforePublication != null) {
            beforePublication.accept(snapshot);
        }
        Set<SectionKey> completionTicket = admissionTicket();
        boolean ticketChanged = completionTicket != initialTicket;
        boolean published = publishCompilerSnapshot(snapshot, sourceLease);
        return new CompilerCaptureResult(
                key,
                initialTicket,
                snapshot,
                published,
                ticketChanged,
                System.nanoTime() - startedNanos
        );
    }

    /**
     * Produces one immutable source-admission plan without touching Minecraft's
     * mutable world. The caller is responsible only for handing the selected
     * keys to the pinned-CFR {@code SectionUpdateTracker} boundary.
     */
    SourceAdmissionPlan plan(
            PackedSectionMembership extractionTarget,
            Comparator<SectionKey> priority,
            int availableInteractiveSlots,
            int availableForegroundSlots,
            boolean cpuBackpressured,
            boolean largeSceneBacklog,
            Function<Set<SectionKey>, Set<SectionKey>> missingSourceQuery
    ) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(missingSourceQuery, "missingSourceQuery");
        if (availableInteractiveSlots < 0 || availableForegroundSlots < 0) {
            throw new IllegalArgumentException("source admission capacities must not be negative");
        }
        PackedSectionMembership retained = retentionTarget(extractionTarget);
        asyncPipeline.reconcileTarget(retained);
        if (retained.isEmpty()) {
            replaceAdmissionTicket(Set.of());
            return SourceAdmissionPlan.empty(retained);
        }

        Set<SectionKey> pendingRefreshKeys = pendingRefreshes.snapshotKeys();
        Map<SectionKey, Long> pendingMutationGenerations = pendingRefreshes.snapshotMutationGenerations();
        int interactiveSlots = interactiveSlots(availableInteractiveSlots);
        int foregroundSlots = foregroundSlots(availableForegroundSlots, cpuBackpressured);
        if (interactiveSlots == 0 && foregroundSlots == 0) {
            replaceAdmissionTicket(Set.of());
            return SourceAdmissionPlan.blocked(retained, pendingMutationGenerations.size());
        }

        List<SectionKey> mutations = selectHighestPrioritySections(
                pendingMutationGenerations.keySet(),
                priority,
                interactiveSlots,
                key -> !asyncPipeline.currentSourceCoversMutation(
                        key,
                        pendingMutationGenerations.getOrDefault(key, 0L)
                )
        );
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(mutations);
        Set<SectionKey> missing = Set.copyOf(Objects.requireNonNull(
                missingSourceQuery.apply(retained),
                "missing source query result"
        ));
        boolean ordinaryRefreshPending = hasOrdinaryRefreshCandidate(
                pendingRefreshKeys,
                pendingMutationGenerations
        );
        int recoverySlots = sourceRecoverySlots(
                foregroundSlots,
                !missing.isEmpty(),
                ordinaryRefreshPending,
                largeSceneBacklog
        );
        List<SectionKey> recovery = selectHighestPrioritySections(
                missing,
                priority,
                recoverySlots,
                key -> !asyncPipeline.hasCurrentSource(key)
                        && !compiledInbox.hasPendingSnapshot(key)
                        && !selected.contains(key)
        );
        selected.addAll(recovery);
        int remainingForegroundSlots = Math.max(0, foregroundSlots - recovery.size());
        int ordinaryRefreshSlots = largeSceneBacklog
                ? Math.min(remainingForegroundSlots, 1)
                : remainingForegroundSlots;
        List<SectionKey> refreshes = selectHighestPrioritySections(
                pendingRefreshKeys,
                priority,
                ordinaryRefreshSlots,
                key -> !pendingMutationGenerations.containsKey(key) && !selected.contains(key)
        );
        selected.addAll(refreshes);
        Set<SectionKey> ticket = immutableOrderedSet(selected, "selected");
        replaceAdmissionTicket(ticket);
        return new SourceAdmissionPlan(
                retained,
                ticket,
                missing,
                mutations,
                recovery,
                refreshes,
                interactiveSlots,
                foregroundSlots,
                recoverySlots,
                ordinaryRefreshSlots,
                pendingMutationGenerations.size(),
                ordinaryRefreshPending,
                false
        );
    }

    static boolean immutableSourceTicketPermitsAdmission(
            boolean mutationTicketPresent,
            boolean bootstrapTicketPresent
    ) {
        return mutationTicketPresent || bootstrapTicketPresent;
    }

    static boolean shouldReuseCurrentImmutableSource(
            boolean mutationTicketPresent,
            boolean currentSourcePresent
    ) {
        return !mutationTicketPresent && currentSourcePresent;
    }

    static boolean immutableSourceRequiredForCurrentTarget(
            boolean mutationTicketPresent,
            boolean targetContainsSection
    ) {
        return mutationTicketPresent || targetContainsSection;
    }

    static int interactiveSlots(int availableSlots) {
        if (availableSlots < 0) {
            throw new IllegalArgumentException("available interactive source slots must not be negative");
        }
        return Math.min(MAX_SOURCE_DIRTY_REQUESTS_PER_FRAME, availableSlots);
    }

    static int foregroundSlots(int availableSlots, boolean cpuBackpressured) {
        if (availableSlots < 0) {
            throw new IllegalArgumentException("available foreground source slots must not be negative");
        }
        int bounded = Math.min(MAX_SOURCE_DIRTY_REQUESTS_PER_FRAME, availableSlots);
        return cpuBackpressured ? Math.min(bounded, 1) : bounded;
    }

    static List<SectionKey> selectHighestPrioritySections(
            Iterable<SectionKey> keys,
            Comparator<SectionKey> priority,
            int limit,
            Predicate<SectionKey> eligible
    ) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(eligible, "eligible");
        if (limit <= 0) {
            return List.of();
        }
        PriorityQueue<SectionKey> selected = new PriorityQueue<>(limit, priority.reversed());
        for (SectionKey key : keys) {
            Objects.requireNonNull(key, "section key");
            if (!eligible.test(key)) {
                continue;
            }
            if (selected.size() < limit) {
                selected.add(key);
            } else if (priority.compare(key, selected.peek()) < 0) {
                selected.poll();
                selected.add(key);
            }
        }
        List<SectionKey> ordered = new ArrayList<>(selected);
        ordered.sort(priority);
        return List.copyOf(ordered);
    }

    /**
     * Preserves planner priority while preventing callers from mutating the published ticket.
     * {@link Set#copyOf(java.util.Collection)} deliberately leaves iteration order unspecified,
     * so it cannot represent a transaction whose consumer dirties sections in priority order.
     */
    private static Set<SectionKey> immutableOrderedSet(Set<SectionKey> keys, String name) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Objects.requireNonNull(keys, name)));
    }

    static int fairSourceRecoverySlots(
            int foregroundAdmissionSlots,
            boolean sourceRecoveryPending,
            boolean ordinaryRefreshPending
    ) {
        if (foregroundAdmissionSlots < 0) {
            throw new IllegalArgumentException("foregroundAdmissionSlots must not be negative");
        }
        if (!sourceRecoveryPending || foregroundAdmissionSlots == 0) {
            return 0;
        }
        return ordinaryRefreshPending ? Math.max(1, (foregroundAdmissionSlots + 1) / 2)
                : foregroundAdmissionSlots;
    }

    static int sourceRecoverySlots(
            int foregroundAdmissionSlots,
            boolean sourceRecoveryPending,
            boolean ordinaryRefreshPending,
            boolean largeSceneBacklog
    ) {
        if (foregroundAdmissionSlots < 0) {
            throw new IllegalArgumentException("foregroundAdmissionSlots must not be negative");
        }
        if (!largeSceneBacklog) {
            return fairSourceRecoverySlots(
                    foregroundAdmissionSlots, sourceRecoveryPending, ordinaryRefreshPending
            );
        }
        if (!sourceRecoveryPending || foregroundAdmissionSlots == 0) {
            return 0;
        }
        return ordinaryRefreshPending ? Math.max(1, foregroundAdmissionSlots - 1) : foregroundAdmissionSlots;
    }

    private static boolean hasOrdinaryRefreshCandidate(
            Set<SectionKey> pendingRefreshKeys,
            Map<SectionKey, Long> pendingMutationGenerations
    ) {
        for (SectionKey key : pendingRefreshKeys) {
            if (!pendingMutationGenerations.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the exact worker-retention set for one source-admission pass.
     *
     * <p>It is the union of the renderer-selected source target and explicit
     * producer refresh tickets. This is intentionally not the current raster
     * target: an accepted block edit must not be cancelled merely because the
     * camera moved, while a later world publication is still authoritative to
     * reject it after chunk retirement.</p>
     */
    synchronized PackedSectionMembership retentionTarget(PackedSectionMembership extractionTarget) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        Set<SectionKey> pendingKeys = pendingRefreshes.snapshotKeys();
        if (retentionExtractionIdentity == extractionTarget && retentionPendingIdentity == pendingKeys) {
            return retentionTarget;
        }
        if (pendingKeys.isEmpty()) {
            retentionExtractionIdentity = extractionTarget;
            retentionPendingIdentity = pendingKeys;
            retentionTarget = extractionTarget;
            return retentionTarget;
        }
        PackedSectionMembership.Builder builder = retentionTargetBuilder.reset(
                extractionTarget.size() + pendingKeys.size()
        );
        for (SectionKey key : extractionTarget) {
            builder.addPacked(pack(key));
        }
        for (SectionKey key : pendingKeys) {
            builder.addPacked(pack(key));
        }
        retentionTarget = builder.buildCanonical(retentionTarget);
        retentionExtractionIdentity = extractionTarget;
        retentionPendingIdentity = pendingKeys;
        return retentionTarget;
    }

    synchronized void reset() {
        sourceLifecycleGeneration.updateAndGet(MinecraftSourceAdmissionOwner::nextGeneration);
        chunkSourceGenerations.clear();
        admissionTicket.set(Set.of());
        lastImmutableSourceRequestFrame.set(Long.MIN_VALUE);
        nextRecoveryDiagnosticNanos.set(0L);
        pendingRefreshes.clear();
        compiledInbox.clear();
        asyncPipeline.reset();
        retentionExtractionIdentity = PackedSectionMembership.empty();
        retentionPendingIdentity = Set.of();
        retentionTarget = PackedSectionMembership.empty();
        retentionTargetBuilder.reset(16);
    }

    /**
     * Retires only resource-derived source state while preserving producer mutation facts.
     * World reset is intentionally stronger and remains owned by {@link #reset()}.
     */
    synchronized ResourceInvalidation invalidateResourceGeneration() {
        sourceLifecycleGeneration.updateAndGet(MinecraftSourceAdmissionOwner::nextGeneration);
        int compilerPayloads = compiledInbox.pendingSnapshots();
        compiledInbox.clear();
        AsyncRtSectionSnapshotPipeline.ResourceInvalidation pipelineInvalidation =
                asyncPipeline.invalidateResourceGeneration();
        admissionTicket.set(Set.of());
        lastImmutableSourceRequestFrame.set(Long.MIN_VALUE);
        retentionExtractionIdentity = PackedSectionMembership.empty();
        retentionPendingIdentity = Set.of();
        retentionTarget = PackedSectionMembership.empty();
        retentionTargetBuilder.reset(16);
        return new ResourceInvalidation(compilerPayloads, pipelineInvalidation, pendingRefreshes.pendingSections());
    }

    /**
     * Removes all local source facts before a cache-retired coordinate can
     * re-enter as a fresh chunk generation.
     */
    synchronized void retireChunks(Set<ChunkKey> retiredChunks) {
        Set<ChunkKey> checked = Set.copyOf(Objects.requireNonNull(retiredChunks, "retiredChunks"));
        if (checked.isEmpty()) {
            return;
        }
        for (ChunkKey chunk : checked) {
            chunkSourceGenerations.compute(chunk, (ignored, generation) ->
                    nextGeneration(generation == null ? 0L : generation));
        }
        pendingRefreshes.discardChunks(checked);
        compiledInbox.discardChunks(checked);
        asyncPipeline.retireChunks(checked);
        admissionTicket.updateAndGet(ticket -> {
            if (ticket.isEmpty()) {
                return ticket;
            }
            java.util.LinkedHashSet<SectionKey> retained = new java.util.LinkedHashSet<>(ticket);
            retained.removeIf(key -> checked.contains(key.chunkKey()));
            return retained.size() == ticket.size() ? ticket : Set.copyOf(retained);
        });
        retentionExtractionIdentity = PackedSectionMembership.empty();
        retentionPendingIdentity = Set.of();
        retentionTarget = PackedSectionMembership.empty();
    }

    private static long pack(SectionKey key) {
        return net.minecraft.core.SectionPos.asLong(key.x(), key.y(), key.z());
    }

    private static long nextGeneration(long current) {
        if (current == Long.MAX_VALUE) {
            throw new IllegalStateException("Minecraft source lifetime generation space exhausted");
        }
        return current + 1L;
    }

    record CompilerSourceLease(long lifecycleGeneration, long chunkGeneration) {
        CompilerSourceLease {
            if (lifecycleGeneration <= 0L || chunkGeneration < 0L) {
                throw new IllegalArgumentException("compiler source lease generations are invalid");
            }
        }
    }

    record ResourceInvalidation(
            int discardedCompilerPayloads,
            AsyncRtSectionSnapshotPipeline.ResourceInvalidation async,
            int retainedProducerFacts
    ) {
        ResourceInvalidation {
            if (discardedCompilerPayloads < 0 || retainedProducerFacts < 0) {
                throw new IllegalArgumentException("resource invalidation counters must not be negative");
            }
            async = Objects.requireNonNull(async, "async");
        }
    }

    record SourceAdmissionPlan(
            PackedSectionMembership retentionTarget,
            Set<SectionKey> ticket,
            Set<SectionKey> missingSources,
            List<SectionKey> mutationSelections,
            List<SectionKey> recoverySelections,
            List<SectionKey> refreshSelections,
            int interactiveSlots,
            int foregroundSlots,
            int recoverySlots,
            int ordinaryRefreshSlots,
            int pendingMutationGenerations,
            boolean ordinaryRefreshPending,
            boolean capacityBlocked
    ) {
        SourceAdmissionPlan {
            retentionTarget = Objects.requireNonNull(retentionTarget, "retentionTarget");
            ticket = immutableOrderedSet(ticket, "ticket");
            missingSources = Set.copyOf(Objects.requireNonNull(missingSources, "missingSources"));
            mutationSelections = List.copyOf(Objects.requireNonNull(mutationSelections, "mutationSelections"));
            recoverySelections = List.copyOf(Objects.requireNonNull(recoverySelections, "recoverySelections"));
            refreshSelections = List.copyOf(Objects.requireNonNull(refreshSelections, "refreshSelections"));
            if (interactiveSlots < 0 || foregroundSlots < 0 || recoverySlots < 0 || ordinaryRefreshSlots < 0
                    || pendingMutationGenerations < 0) {
                throw new IllegalArgumentException("source admission plan counters must not be negative");
            }
        }

        static SourceAdmissionPlan empty(PackedSectionMembership retentionTarget) {
            return new SourceAdmissionPlan(
                    retentionTarget, Set.of(), Set.of(), List.of(), List.of(), List.of(),
                    0, 0, 0, 0, 0, false, false
            );
        }

        static SourceAdmissionPlan blocked(PackedSectionMembership retentionTarget, int pendingMutations) {
            return new SourceAdmissionPlan(
                    retentionTarget, Set.of(), Set.of(), List.of(), List.of(), List.of(),
                    0, 0, 0, 0, pendingMutations, false, true
            );
        }
    }

    enum SourceAdmissionDecision {
        NOT_REQUIRED,
        ACCEPTED,
        RETRY_REQUIRED
    }

    record SourceAdmissionResult(
            SectionKey key,
            int sourceFlags,
            long mutationGeneration,
            SourceAdmissionDecision decision,
            AsyncRtSectionSnapshotPipeline.SourceAdmission submission
    ) {
        SourceAdmissionResult {
            key = Objects.requireNonNull(key, "key");
            decision = Objects.requireNonNull(decision, "decision");
            if (mutationGeneration < 0L) {
                throw new IllegalArgumentException("mutation generation must not be negative");
            }
        }

        static SourceAdmissionResult notRequired(SectionKey key, int sourceFlags, long mutationGeneration) {
            return new SourceAdmissionResult(
                    key, sourceFlags, mutationGeneration, SourceAdmissionDecision.NOT_REQUIRED, null
            );
        }

        static SourceAdmissionResult retry(SectionKey key, int sourceFlags, long mutationGeneration) {
            return new SourceAdmissionResult(
                    key, sourceFlags, mutationGeneration, SourceAdmissionDecision.RETRY_REQUIRED, null
            );
        }

        static SourceAdmissionResult acceptedWithoutSubmission(
                SectionKey key,
                int sourceFlags,
                long mutationGeneration
        ) {
            return new SourceAdmissionResult(
                    key, sourceFlags, mutationGeneration, SourceAdmissionDecision.ACCEPTED, null
            );
        }

        static SourceAdmissionResult fromSubmission(
                SectionKey key,
                int sourceFlags,
                long mutationGeneration,
                AsyncRtSectionSnapshotPipeline.SourceAdmission submission
        ) {
            AsyncRtSectionSnapshotPipeline.SourceAdmission checked =
                    Objects.requireNonNull(submission, "submission");
            return new SourceAdmissionResult(
                    key,
                    sourceFlags,
                    mutationGeneration,
                    checked.retryRequired() ? SourceAdmissionDecision.RETRY_REQUIRED : SourceAdmissionDecision.ACCEPTED,
                    checked
            );
        }
    }

    record CompilerCaptureResult(
            SectionKey key,
            Set<SectionKey> initialTicket,
            SectionVoxelSnapshot snapshot,
            boolean published,
            boolean ticketChanged,
            long elapsedNanos
    ) {
        CompilerCaptureResult {
            key = Objects.requireNonNull(key, "key");
            initialTicket = Set.copyOf(Objects.requireNonNull(initialTicket, "initialTicket"));
            if (elapsedNanos < 0L) {
                throw new IllegalArgumentException("compiler capture duration must not be negative");
            }
            if (snapshot == null && (published || ticketChanged || elapsedNanos != 0L)) {
                throw new IllegalArgumentException("uncaptured compiler source cannot have publication state");
            }
            if (snapshot != null && !key.equals(snapshot.key())) {
                throw new IllegalArgumentException("compiler snapshot key must match capture key");
            }
        }

        static CompilerCaptureResult notCaptured(SectionKey key, Set<SectionKey> initialTicket) {
            return new CompilerCaptureResult(key, initialTicket, null, false, false, 0L);
        }

        boolean captured() {
            return snapshot != null;
        }
    }
}
