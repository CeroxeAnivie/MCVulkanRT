package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;
import java.util.Set;

/**
 * Owns bounded bootstrap advancement before the first RT world front commits.
 *
 * <p>Minecraft's loading UI and early frustum are platform facts, while
 * foreground epoch settlement and native submission are renderer facts. This
 * coordinator preserves that distinction: hooks decide epoch policy, but all
 * drained updates travel through the same transaction executor as steady-state work.</p>
 */
public final class RendererBootstrapCoordinator {
    private final RendererUpdateLoop updateLoop;
    private final SectionMeshCache sectionMeshCache;
    private final RendererFrameTransactionExecutor transactionExecutor;
    private final Hooks hooks;

    public RendererBootstrapCoordinator(
            RendererUpdateLoop updateLoop,
            SectionMeshCache sectionMeshCache,
            RendererFrameTransactionExecutor transactionExecutor,
            Hooks hooks
    ) {
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.sectionMeshCache = Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        this.transactionExecutor = Objects.requireNonNull(transactionExecutor, "transactionExecutor");
        this.hooks = Objects.requireNonNull(hooks, "hooks");
    }

    public void prepareTerrainFrame(
            int renderDistanceSections,
            boolean loadingScreenActive,
            Set<ChunkKey> pendingBridgeChunkKeys,
            Set<SectionKey> pendingBridgeSectionKeys
    ) {
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        pendingBridgeChunkKeys = Set.copyOf(Objects.requireNonNull(pendingBridgeChunkKeys, "pendingBridgeChunkKeys"));
        pendingBridgeSectionKeys = Set.copyOf(Objects.requireNonNull(pendingBridgeSectionKeys, "pendingBridgeSectionKeys"));
        hooks.observeTerrainPreparation(loadingScreenActive, pendingBridgeChunkKeys, pendingBridgeSectionKeys);
        hooks.updatePendingBridgeChunkKeys(pendingBridgeChunkKeys);

        RendererFrameState frameState = hooks.latestFrameState();
        hooks.observeBridgeTerrainBacklog(
                frameState,
                renderDistanceSections,
                pendingBridgeChunkKeys,
                pendingBridgeSectionKeys
        );
        if (!hooks.bootstrapTerrainPreparationRequired()) {
            hooks.updateForegroundSectionKeys(Set.of());
            return;
        }

        hooks.observeLoadingFrame(
                frameState,
                sectionMeshCache,
                renderDistanceSections,
                loadingScreenActive,
                hooks.snapshotPendingTerrainSectionKeys()
        );
        hooks.publishForegroundEpoch();
        hooks.updateForegroundSectionKeys(hooks.bootstrapPrioritySectionKeys());
        advance(RendererFrameTransactionExecutor.Source.TERRAIN_PREPARATION, false, !hooks.hasCommittedReplacementFrame());
    }

    /** Performs a non-waiting bootstrap advancement around existing vanilla work. */
    public void pump() {
        if (!hooks.bootstrapPumpRequired()) {
            return;
        }
        advance(RendererFrameTransactionExecutor.Source.BOOTSTRAP_PUMP, true, true);
    }

    private void advance(RendererFrameTransactionExecutor.Source source, boolean logPump, boolean bootstrapMode) {
        RendererFrameUpdate update = updateLoop.drainFrameUpdates(bootstrapMode);
        if (logPump) {
            hooks.logBootstrapPump(update);
        }
        hooks.observeUpdateStages(update);
        hooks.publishBootstrapGeneration(update);
        RendererFrameTransactionExecutor.Execution execution = transactionExecutor.submit(source, update);
        if (execution.readyForSceneUpdatesBeforeSubmission() && execution.accepted()) {
            hooks.rememberSubmittedUpdate(update);
        }
        hooks.maybeSubmitRtMeshBackfill(update);
        hooks.acceptRtAuthoritativeBuildView();
        hooks.observeRtTrace();
    }

    /** Minecraft/takeover policy implemented by the renderer lifecycle owner. */
    public interface Hooks {
        void updatePendingBridgeChunkKeys(Set<ChunkKey> pendingBridgeChunkKeys);

        RendererFrameState latestFrameState();

        void updateForegroundSectionKeys(Set<SectionKey> sectionKeys);

        Set<SectionKey> snapshotPendingTerrainSectionKeys();

        boolean hasCommittedReplacementFrame();

        void observeTerrainPreparation(
                boolean loadingScreenActive,
                Set<ChunkKey> pendingBridgeChunkKeys,
                Set<SectionKey> pendingBridgeSectionKeys
        );

        void observeBridgeTerrainBacklog(
                RendererFrameState frameState,
                int renderDistanceSections,
                Set<ChunkKey> pendingBridgeChunkKeys,
                Set<SectionKey> pendingBridgeSectionKeys
        );

        boolean bootstrapTerrainPreparationRequired();

        void observeLoadingFrame(
                RendererFrameState frameState,
                SectionMeshCache sectionMeshCache,
                int renderDistanceSections,
                boolean loadingScreenActive,
                Set<SectionKey> pendingTerrainSectionKeys
        );

        void publishForegroundEpoch();

        Set<SectionKey> bootstrapPrioritySectionKeys();

        boolean bootstrapPumpRequired();

        void logBootstrapPump(RendererFrameUpdate update);

        void observeUpdateStages(RendererFrameUpdate update);

        void publishBootstrapGeneration(RendererFrameUpdate update);

        void rememberSubmittedUpdate(RendererFrameUpdate update);

        void maybeSubmitRtMeshBackfill(RendererFrameUpdate update);

        void acceptRtAuthoritativeBuildView();

        void observeRtTrace();
    }
}
