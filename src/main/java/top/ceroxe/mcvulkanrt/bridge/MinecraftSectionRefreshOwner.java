package top.ceroxe.mcvulkanrt.bridge;

import org.slf4j.Logger;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Owns Minecraft dirty-section producer facts until immutable source admission consumes them.
 *
 * <p>Every refresh uses a non-generating loaded-chunk lookup. Mutation generations are admitted
 * independently of visibility, while ordinary lighting dirtiness remains view-scoped. A flush is
 * observation-only: it never removes a fact; only successful source admission may acknowledge it.</p>
 */
final class MinecraftSectionRefreshOwner<T> {
    private final MinecraftSourceAdmissionOwner<T> sourceAdmission;
    private final Function<SectionKey, T> nonGeneratingLookup;
    private final BiPredicate<T, SectionKey> validSection;
    private final Predicate<SectionKey> visibleSection;
    private final BiConsumer<T, SectionKey> geometryRefresh;
    private final Logger logger;
    private final RenderObservationFailures failures;

    MinecraftSectionRefreshOwner(
            MinecraftSourceAdmissionOwner<T> sourceAdmission,
            Function<SectionKey, T> nonGeneratingLookup,
            BiPredicate<T, SectionKey> validSection,
            Predicate<SectionKey> visibleSection,
            BiConsumer<T, SectionKey> geometryRefresh,
            Logger logger,
            RenderObservationFailures failures
    ) {
        this.sourceAdmission = Objects.requireNonNull(sourceAdmission, "sourceAdmission");
        this.nonGeneratingLookup = Objects.requireNonNull(nonGeneratingLookup, "nonGeneratingLookup");
        this.validSection = Objects.requireNonNull(validSection, "validSection");
        this.visibleSection = Objects.requireNonNull(visibleSection, "visibleSection");
        this.geometryRefresh = Objects.requireNonNull(geometryRefresh, "geometryRefresh");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.failures = Objects.requireNonNull(failures, "failures");
    }

    EnqueueResult enqueue(SectionKey key, int sourceFlags) {
        SectionKey checkedKey = Objects.requireNonNull(key, "key");
        if ((sourceFlags & PendingSectionRefreshes.SUPPORTED_SOURCE_FLAGS) == 0) {
            throw new IllegalArgumentException("section refresh requires supported source provenance");
        }
        boolean mutation = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
        try {
            T chunk = nonGeneratingLookup.apply(checkedKey);
            if (chunk == null) {
                recordDecision(checkedKey, mutation, SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED, -1L, 1L);
                return new EnqueueResult(EnqueueOutcome.CHUNK_UNAVAILABLE, 0L);
            }
            geometryRefresh.accept(chunk, checkedKey);
            if (!shouldRetainSectionRefreshTicket(sourceFlags, visibleSection.test(checkedKey))) {
                recordDecision(checkedKey, mutation, SectionLifecycleFlightRecorder.OUTCOME_STALE, -1L, 2L);
                return new EnqueueResult(EnqueueOutcome.OUTSIDE_AUTHORITY, 0L);
            }
            if (!validSection.test(chunk, checkedKey)) {
                recordDecision(checkedKey, mutation, SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED, -1L, 3L);
                return new EnqueueResult(EnqueueOutcome.INVALID_SECTION, 0L);
            }

            PendingSectionRefresh<T> pending = sourceAdmission.pendingRefreshes().enqueue(
                    checkedKey, chunk, checkedKey.y(), sourceFlags
            );
            if (mutation) {
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_MUTATION_OBSERVED,
                        SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        checkedKey, 0, -1L, pending.mutationGeneration(), -1L,
                        pending.sourceFlags(), sourceAdmission.pendingRefreshes().pendingSections(), 0L
                );
            }
            recordDecision(
                    checkedKey, mutation, SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    mutation ? pending.mutationGeneration() : -1L, 0L
            );
            return new EnqueueResult(EnqueueOutcome.ACCEPTED, pending.mutationGeneration());
        } catch (RuntimeException | LinkageError failure) {
            recordDecision(checkedKey, mutation, SectionLifecycleFlightRecorder.OUTCOME_FAILED, -1L, 4L);
            long count = failures.record();
            if (failures.shouldLog(count)) {
                logger.warn(
                        "observation hook failed: hook=enqueueSectionRefresh, section=({}, {}, {}), failures={}",
                        checkedKey.x(), checkedKey.y(), checkedKey.z(), count, failure
                );
            }
            return new EnqueueResult(EnqueueOutcome.FAILED, 0L);
        }
    }

    FlushResult observePending(int maxSections, RendererFrameState frameState) {
        if (maxSections < 0) throw new IllegalArgumentException("maxSections must not be negative");
        int before = sourceAdmission.pendingRefreshes().pendingSections();
        int observed = 0;
        for (PendingSectionRefresh<T> refresh : sourceAdmission.pendingRefreshes().peek(maxSections, frameState)) {
            long currentMutation = sourceAdmission.asyncPipeline().currentMutationGeneration(refresh.key());
            boolean generationOwned = refresh.mutationGeneration() > 0L
                    && currentMutation >= refresh.mutationGeneration();
            RtForegroundAdmissionFlightRecorder.recordSection(
                    refresh.key(),
                    "sectionRefreshAwaitLevelExtractorSource",
                    "generationOwned=" + generationOwned
                            + ", mutationGeneration=" + refresh.mutationGeneration()
                            + ", currentMutationGeneration=" + currentMutation
                            + ", sourceFlags=0x" + Integer.toHexString(refresh.sourceFlags())
                            + ", action=retainUntilGenerationAdmission"
            );
            observed++;
        }
        return new FlushResult(before, sourceAdmission.pendingRefreshes().pendingSections(), observed);
    }

    static boolean shouldRetainSectionRefreshTicket(int sourceFlags, boolean visible) {
        return (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0 || visible;
    }

    private void recordDecision(
            SectionKey key, boolean mutation, int outcome, long mutationGeneration, long reason
    ) {
        if (!mutation) return;
        SectionLifecycleFlightRecorder.record(
                SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_REFRESH_DECISION,
                SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                outcome,
                key, 0, -1L, mutationGeneration, -1L,
                SceneUpdateBatch.SOURCE_BLOCK_MUTATION,
                sourceAdmission.pendingRefreshes().pendingSections(), reason
        );
    }

    enum EnqueueOutcome {
        ACCEPTED,
        CHUNK_UNAVAILABLE,
        OUTSIDE_AUTHORITY,
        INVALID_SECTION,
        FAILED
    }

    record EnqueueResult(EnqueueOutcome outcome, long mutationGeneration) {
        EnqueueResult {
            outcome = Objects.requireNonNull(outcome, "outcome");
            if (mutationGeneration < 0L) throw new IllegalArgumentException("mutationGeneration must not be negative");
            if (outcome != EnqueueOutcome.ACCEPTED && mutationGeneration != 0L) {
                throw new IllegalArgumentException("rejected refresh cannot own a mutation generation");
            }
        }
    }

    record FlushResult(int pendingBefore, int pendingAfter, int observed) {
        FlushResult {
            if (pendingBefore < 0 || pendingAfter < 0 || observed < 0 || observed > pendingBefore) {
                throw new IllegalArgumentException("section refresh flush counters are inconsistent");
            }
        }
    }
}
