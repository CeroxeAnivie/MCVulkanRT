package top.ceroxe.mcvulkanrt.bridge;

import org.slf4j.Logger;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Owns one bounded immutable-source request transaction at the pinned CFR dirty-tracker boundary.
 *
 * <p>Planning, capacity, diagnostics and dirty publication are deliberately indivisible. A caller
 * cannot inspect one plan and accidentally dirty keys from a later generation, nor can renderer
 * backpressure suppress the independent interactive mutation lane.</p>
 */
final class MinecraftSourceRequestOwner<T> {
    private final MinecraftSourceAdmissionOwner<T> admission;
    private final Function<Set<SectionKey>, Set<SectionKey>> missingSourceQuery;
    private final Logger logger;

    MinecraftSourceRequestOwner(
            MinecraftSourceAdmissionOwner<T> admission,
            Function<Set<SectionKey>, Set<SectionKey>> missingSourceQuery,
            Logger logger
    ) {
        this.admission = Objects.requireNonNull(admission, "admission");
        this.missingSourceQuery = Objects.requireNonNull(missingSourceQuery, "missingSourceQuery");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    RequestResult request(
            PackedSectionMembership extractionTarget,
            RendererFrameState frameState,
            RendererUpdateLoop.BacklogSnapshot backlog,
            DirtySectionSink dirtySink
    ) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        RendererUpdateLoop.BacklogSnapshot checkedBacklog = Objects.requireNonNull(backlog, "backlog");
        DirtySectionSink checkedSink = Objects.requireNonNull(dirtySink, "dirtySink");
        RendererFrameState effectiveFrame = frameState == null ? RendererFrameState.unavailable() : frameState;
        long frameSequence = effectiveFrame.valid() ? effectiveFrame.sequence() : Long.MIN_VALUE;
        if (!admission.claimImmutableSourceRequestFrame(frameSequence)) {
            return RequestResult.duplicate(frameSequence);
        }

        MinecraftSourceAdmissionOwner.SourceAdmissionPlan plan = admission.plan(
                extractionTarget,
                priority(effectiveFrame),
                admission.asyncPipeline().availableInteractiveAdmissionSlots(),
                admission.asyncPipeline().availableForegroundAdmissionSlots(),
                checkedBacklog.isCpuBackpressured(),
                checkedBacklog.hasLargeSceneBacklog(),
                missingSourceQuery
        );
        recordRecoveryDecision(frameSequence, plan, checkedBacklog);
        SourceAdmissionPressureFlightRecorder.record(
                frameSequence,
                plan.retentionTarget().size(),
                plan.pendingMutationGenerations(),
                plan.missingSources().size(),
                plan.interactiveSlots(),
                plan.foregroundSlots(),
                plan.recoverySlots(),
                plan.ordinaryRefreshSlots(),
                plan.ordinaryRefreshPending(),
                checkedBacklog
        );
        for (SectionKey key : plan.ticket()) checkedSink.markDirty(key);
        return new RequestResult(frameSequence, false, plan);
    }

    static Comparator<SectionKey> priority(RendererFrameState frameState) {
        Comparator<SectionKey> stable = Comparator.comparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y)
                .thenComparingInt(SectionKey::z);
        if (frameState == null || !frameState.valid()) return stable;
        int cameraX = MinecraftSectionCoordinates.section(frameState.cameraX());
        int cameraY = MinecraftSectionCoordinates.section(frameState.cameraY());
        int cameraZ = MinecraftSectionCoordinates.section(frameState.cameraZ());
        return Comparator
                .comparingLong((SectionKey key) -> Math.max(
                        MinecraftSectionCoordinates.absoluteDifference(key.x(), cameraX),
                        MinecraftSectionCoordinates.absoluteDifference(key.z(), cameraZ)
                ))
                .thenComparingLong(key -> MinecraftSectionCoordinates.absoluteDifference(key.y(), cameraY))
                .thenComparing(stable);
    }

    private void recordRecoveryDecision(
            long frameSequence,
            MinecraftSourceAdmissionOwner.SourceAdmissionPlan plan,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        Set<SectionKey> missingSources = plan.missingSources();
        if (missingSources.isEmpty() || !admission.claimRecoveryDiagnosticWindow(System.nanoTime())) return;
        int currentWorker = 0;
        int compiledPending = 0;
        int mutationOwned = 0;
        int eligibleNotSelected = 0;
        SectionKey firstCurrentWorker = null;
        SectionKey firstCompiledPending = null;
        SectionKey firstEligible = null;
        for (SectionKey key : missingSources) {
            if (plan.recoverySelections().contains(key)) continue;
            if (admission.asyncPipeline().hasCurrentSource(key)) {
                currentWorker++;
                if (firstCurrentWorker == null) firstCurrentWorker = key;
            } else if (admission.hasPendingCompilerSnapshot(key)) {
                compiledPending++;
                if (firstCompiledPending == null) firstCompiledPending = key;
            } else if (plan.mutationSelections().contains(key)) {
                mutationOwned++;
            } else {
                eligibleNotSelected++;
                if (firstEligible == null) firstEligible = key;
            }
        }
        logger.warn(
                "rt source recovery decision: frame={}, missing={}, slots={}, selected={}, "
                        + "currentWorker={}, compiledPending={}, mutationOwned={}, eligibleNotSelected={}, "
                        + "firstCurrentWorker={}, firstCompiledPending={}, firstEligible={}, backlog={}",
                frameSequence, missingSources.size(), plan.recoverySlots(), plan.recoverySelections().size(),
                currentWorker, compiledPending, mutationOwned, eligibleNotSelected,
                firstCurrentWorker, firstCompiledPending, firstEligible, backlog
        );
        recordReason(firstCurrentWorker, 1, frameSequence, missingSources.size(), currentWorker);
        recordReason(firstCompiledPending, 2, frameSequence, missingSources.size(), compiledPending);
        recordReason(firstEligible, 4, frameSequence, missingSources.size(), eligibleNotSelected);
        if (!plan.recoverySelections().isEmpty()) {
            recordReason(
                    plan.recoverySelections().getFirst(), 5, frameSequence,
                    missingSources.size(), plan.recoverySelections().size()
            );
        }
    }

    private static void recordReason(
            SectionKey key, int reason, long frameSequence, int missingSources, int reasonCount
    ) {
        if (key == null) return;
        SectionLifecycleFlightRecorder.record(
                SectionLifecycleFlightRecorder.STAGE_SOURCE_RECOVERY_DECISION,
                SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                reason == 5 ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                        : SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED,
                key, reason, frameSequence, -1L, -1L,
                SceneUpdateBatch.SOURCE_CHUNK_STREAMING, reasonCount, missingSources
        );
    }

    @FunctionalInterface
    interface DirtySectionSink {
        void markDirty(SectionKey key);
    }

    record RequestResult(
            long frameSequence,
            boolean duplicateFrame,
            MinecraftSourceAdmissionOwner.SourceAdmissionPlan plan
    ) {
        RequestResult {
            plan = Objects.requireNonNull(plan, "plan");
        }

        static RequestResult duplicate(long frameSequence) {
            return new RequestResult(
                    frameSequence,
                    true,
                    MinecraftSourceAdmissionOwner.SourceAdmissionPlan.empty(PackedSectionMembership.empty())
            );
        }
    }
}
