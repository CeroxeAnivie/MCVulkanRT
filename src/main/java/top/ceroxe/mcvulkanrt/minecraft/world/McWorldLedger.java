package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Client-thread authoritative reducer for lightweight Minecraft world facts.
 *
 * <p>The ledger does not extract geometry, copy textures, or call Renderer Core. It only orders
 * facts, assigns identities, validates asynchronous tickets, and leases immutable change sets.
 * Facts arriving while a lease is applied are accumulated in a successor batch, so acknowledging
 * the predecessor cannot erase reentrant or cross-frame work.</p>
 */
public final class McWorldLedger {
    private final Thread ownerThread;
    private final Map<SectionKey, McMutableSection> sections = new LinkedHashMap<>();
    private final Set<ChunkKey> residentChunks = new LinkedHashSet<>();
    private long worldEpoch;
    private long resourceEpoch;
    private long nextEventSequence = 1L;
    private long nextLeaseId = 1L;
    private long nextSectionIncarnation = 1L;
    private long nextCompileRequest = 1L;
    private boolean attached;
    private McWorldPendingBatch pending;
    private McWorldChangeSet inFlight;

    public McWorldLedger(Thread ownerThread) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    public McWorldVersion attachWorld() {
        requireOwnerThread();
        transitionWorld(true);
        return version();
    }

    public McWorldVersion detachWorld() {
        requireOwnerThread();
        if (!attached && worldEpoch > 0L) {
            return version();
        }
        transitionWorld(false);
        return version();
    }

    public McWorldVersion version() {
        requireOwnerThread();
        requireInitialized();
        return new McWorldVersion(worldEpoch, resourceEpoch);
    }

    public void resourceReloadCompleted() {
        requireActiveWorld();
        resourceEpoch = increment(resourceEpoch, "resource epoch");
        long sequence = recordEvent();
        pending.markResourceReloaded();
        pending.recordResourceReload(McDirtyReason.RESOURCE_RELOAD.bit(), worldEpoch, sections.values());
        pending.include(sequence);
    }

    public void enterChunk(ChunkKey chunkKey, Set<SectionKey> sectionKeys) {
        requireActiveWorld();
        ChunkKey checkedChunk = Objects.requireNonNull(chunkKey, "chunkKey");
        Set<SectionKey> checkedSections = Set.copyOf(Objects.requireNonNull(sectionKeys, "sectionKeys"));
        for (SectionKey key : checkedSections) {
            if (!key.chunkKey().equals(checkedChunk)) {
                throw new IllegalArgumentException("section belongs to another chunk: " + key);
            }
        }
        boolean changed = false;
        if (residentChunks.add(checkedChunk)) {
            pending.recordChunkMembership(checkedChunk, false, true);
            changed = true;
        }
        for (SectionKey key : checkedSections) {
            if (sections.containsKey(key)) {
                continue;
            }
            McMutableSection section = new McMutableSection(key, incrementIncarnation());
            sections.put(key, section);
            pending.recordEntered(section.snapshot(worldEpoch), McDirtyReason.CHUNK_ENTER.bit());
            changed = true;
        }
        if (changed) {
            pending.include(recordEvent());
        }
    }

    public void retireChunk(ChunkKey chunkKey) {
        requireActiveWorld();
        ChunkKey checked = Objects.requireNonNull(chunkKey, "chunkKey");
        boolean changed = false;
        if (residentChunks.remove(checked)) {
            pending.recordChunkMembership(checked, true, false);
            changed = true;
        }
        var iterator = sections.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<SectionKey, McMutableSection> entry = iterator.next();
            if (!entry.getKey().chunkKey().equals(checked)) {
                continue;
            }
            pending.recordRetired(
                    entry.getValue().snapshot(worldEpoch),
                    McDirtyReason.CHUNK_RETIRE.bit()
            );
            iterator.remove();
            changed = true;
        }
        if (changed) {
            pending.include(recordEvent());
        }
    }

    /** Admits one section that changed from Vanilla-empty to renderable without re-entering its chunk. */
    public McSectionRevision enterSection(SectionKey sectionKey, McDirtyReason reason) {
        requireActiveWorld();
        SectionKey checked = Objects.requireNonNull(sectionKey, "sectionKey");
        McDirtyReason checkedReason = Objects.requireNonNull(reason, "reason");
        if (!residentChunks.contains(checked.chunkKey())) {
            throw new IllegalArgumentException("section belongs to a non-resident chunk: " + checked);
        }
        McMutableSection existing = sections.get(checked);
        if (existing != null) {
            return existing.snapshot(worldEpoch);
        }
        McMutableSection entered = new McMutableSection(checked, incrementIncarnation());
        sections.put(checked, entered);
        McSectionRevision revision = entered.snapshot(worldEpoch);
        pending.recordEntered(revision, checkedReason.bit());
        pending.include(recordEvent());
        return revision;
    }

    /** Retires geometry for a section that became Vanilla-empty while keeping its chunk resident. */
    public boolean retireSection(SectionKey sectionKey, McDirtyReason reason) {
        requireActiveWorld();
        SectionKey checked = Objects.requireNonNull(sectionKey, "sectionKey");
        McDirtyReason checkedReason = Objects.requireNonNull(reason, "reason");
        McMutableSection retired = sections.remove(checked);
        if (retired == null) {
            return false;
        }
        pending.recordRetired(retired.snapshot(worldEpoch), checkedReason.bit());
        pending.include(recordEvent());
        return true;
    }

    public McSectionRevision invalidateSection(
            SectionKey sectionKey,
            int dependencyMask,
            McDirtyReason reason
    ) {
        requireActiveWorld();
        int checkedMask = McSectionDependency.requireValidMask(dependencyMask);
        McDirtyReason checkedReason = Objects.requireNonNull(reason, "reason");
        McMutableSection section = requireLiveSection(sectionKey);
        McSectionRevision before = section.snapshot(worldEpoch);
        section.increment(checkedMask);
        McSectionRevision after = section.snapshot(worldEpoch);
        long sequence = recordEvent();
        pending.recordChanged(before, after, checkedReason.bit());
        pending.include(sequence);
        return after;
    }

    public McSectionCompileTicket issueCompileTicket(
            SectionKey sectionKey,
            McCompileLane lane,
            int dirtyReasonMask,
            long requestedNanos
    ) {
        requireActiveWorld();
        McCompileLane checkedLane = Objects.requireNonNull(lane, "lane");
        int checkedReasons = McDirtyReason.requireValidMask(dirtyReasonMask);
        McMutableSection section = requireLiveSection(sectionKey);
        long requestSequence = incrementCompileRequest();
        section.markRequested(checkedLane, requestSequence);
        return new McSectionCompileTicket(
                requestSequence,
                version(),
                section.snapshot(worldEpoch),
                checkedLane,
                checkedReasons,
                requestedNanos
        );
    }

    public McCompileAcceptance acceptCompileCompletion(McSectionCompileTicket ticket) {
        McCompileAcceptance acceptance = classifyCompileCompletion(ticket);
        if (acceptance != McCompileAcceptance.ACCEPTED) {
            return acceptance;
        }
        McSectionCompileTicket checked = Objects.requireNonNull(ticket, "ticket");
        McMutableSection current = sections.get(checked.sectionRevision().sectionKey());
        current.markAccepted(checked.lane(), checked.requestSequence());
        long sequence = recordEvent();
        pending.recordAccepted(
                current.snapshot(worldEpoch),
                checked.dirtyReasonMask(),
                checked.lane(),
                checked.requestSequence()
        );
        pending.include(sequence);
        return McCompileAcceptance.ACCEPTED;
    }

    /** Pure owner-thread classification used before a coordinator retains a heavy payload. */
    public McCompileAcceptance classifyCompileCompletion(McSectionCompileTicket ticket) {
        requireOwnerThread();
        McSectionCompileTicket checked = Objects.requireNonNull(ticket, "ticket");
        if (!attached || checked.worldVersion().worldEpoch() != worldEpoch) {
            return McCompileAcceptance.WRONG_WORLD;
        }
        McMutableSection current = sections.get(checked.sectionRevision().sectionKey());
        if (current == null) {
            return McCompileAcceptance.RETIRED_SECTION;
        }
        McSectionRevision expected = checked.sectionRevision();
        McSectionRevision actual = current.snapshot(worldEpoch);
        if (expected.incarnation() != actual.incarnation()) {
            return McCompileAcceptance.REPLACED_SECTION;
        }
        int dependencies = checked.lane().dependencyMask();
        if (McSectionDependency.contains(dependencies, McSectionDependency.SOURCE)
                && expected.sourceRevision() != actual.sourceRevision()) {
            return McCompileAcceptance.STALE_SOURCE;
        }
        if (McSectionDependency.contains(dependencies, McSectionDependency.MATERIAL)
                && (checked.worldVersion().resourceEpoch() != resourceEpoch
                        || expected.materialRevision() != actual.materialRevision())) {
            return McCompileAcceptance.STALE_MATERIAL;
        }
        if (McSectionDependency.contains(dependencies, McSectionDependency.LIGHTING)
                && expected.lightRevision() != actual.lightRevision()) {
            return McCompileAcceptance.STALE_LIGHTING;
        }
        long latest = current.latestRequested(checked.lane());
        if (checked.requestSequence() != latest) {
            return McCompileAcceptance.SUPERSEDED_REQUEST;
        }
        long accepted = current.latestAccepted(checked.lane());
        if (accepted == checked.requestSequence()) {
            return McCompileAcceptance.DUPLICATE_COMPLETION;
        }
        return McCompileAcceptance.ACCEPTED;
    }

    /** Returns the same unacknowledged lease until the caller acknowledges it. */
    public McWorldChangeSet beginPublication() {
        requireOwnerThread();
        if (inFlight != null) {
            return inFlight;
        }
        if (pending == null || pending.isEmpty()) {
            return null;
        }
        inFlight = pending.freeze(
                incrementLeaseId(),
                version(),
                residentChunks,
                sections.keySet()
        );
        pending = new McWorldPendingBatch();
        return inFlight;
    }

    public void acknowledge(long leaseId) {
        requireOwnerThread();
        if (inFlight == null || inFlight.leaseId() != leaseId) {
            throw new IllegalArgumentException("unknown world change-set lease: " + leaseId);
        }
        inFlight = null;
    }

    public int residentChunkCount() {
        requireOwnerThread();
        return residentChunks.size();
    }

    public int residentSectionCount() {
        requireOwnerThread();
        return sections.size();
    }

    public boolean containsSection(SectionKey sectionKey) {
        requireOwnerThread();
        return sections.containsKey(Objects.requireNonNull(sectionKey, "sectionKey"));
    }

    private void transitionWorld(boolean attach) {
        // A lease belongs to exactly one world epoch. Retrying it after a level transition would
        // hide the new reset publication behind stale work and can resurrect retired terrain.
        inFlight = null;
        worldEpoch = increment(worldEpoch, "world epoch");
        resourceEpoch = 1L;
        attached = attach;
        residentChunks.clear();
        sections.clear();
        long sequence = recordEvent();
        pending = new McWorldPendingBatch();
        pending.markWorldReset();
        pending.include(sequence);
    }

    private McMutableSection requireLiveSection(SectionKey key) {
        SectionKey checked = Objects.requireNonNull(key, "sectionKey");
        McMutableSection section = sections.get(checked);
        if (section == null) {
            throw new IllegalArgumentException("section is not resident: " + checked);
        }
        return section;
    }

    private void requireActiveWorld() {
        requireOwnerThread();
        if (!attached) {
            throw new IllegalStateException("no Minecraft world is attached");
        }
    }

    private void requireInitialized() {
        if (worldEpoch <= 0L) {
            throw new IllegalStateException("Minecraft world ledger is not initialized");
        }
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException(
                    "Minecraft world ledger accessed from non-owner thread: " + Thread.currentThread().getName()
            );
        }
    }

    private long recordEvent() {
        long sequence = nextEventSequence;
        nextEventSequence = increment(nextEventSequence, "event sequence");
        return sequence;
    }

    private long incrementIncarnation() {
        long value = nextSectionIncarnation;
        nextSectionIncarnation = increment(nextSectionIncarnation, "section incarnation");
        return value;
    }

    private long incrementCompileRequest() {
        long value = nextCompileRequest;
        nextCompileRequest = increment(nextCompileRequest, "compile request sequence");
        return value;
    }

    private long incrementLeaseId() {
        long value = nextLeaseId;
        nextLeaseId = increment(nextLeaseId, "lease sequence");
        return value;
    }

    private static long increment(long value, String name) {
        try {
            return Math.incrementExact(value);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException(name + " exhausted", overflow);
        }
    }

}
