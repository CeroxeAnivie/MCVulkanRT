package top.ceroxe.mcvulkanrt.minecraft;

import top.ceroxe.mcvulkanrt.minecraft.publication.McRendererWorldPublicationSink;
import top.ceroxe.mcvulkanrt.minecraft.publication.McRendererWorldPublisher;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipDelta;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipReducer;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainCompilePipeline;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainPipelineCycleReport;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainPipelineLimits;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureResult;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionMailbox;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;

import java.util.Objects;

/** Small owner-thread composition root for bridge facts; it contains no extraction or rendering. */
final class McBridgeRuntime implements AutoCloseable {
    private final Thread ownerThread;
    private final McWorldLedger worldLedger;
    private final McRendererWorldPublicationSink renderer;
    private final McTerrainPipelineLimits terrainLimits;
    private Object levelIdentity;
    private McTerrainCompilePipeline terrainPipeline;
    private McRendererWorldPublisher detachedPublisher;
    private boolean closed;

    McBridgeRuntime(
            Thread ownerThread,
            McRendererWorldPublicationSink renderer,
            McTerrainPipelineLimits terrainLimits
    ) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.terrainLimits = Objects.requireNonNull(terrainLimits, "terrainLimits");
        worldLedger = new McWorldLedger(ownerThread);
    }

    void onLevelChanged(Object nextLevelIdentity) {
        requireOpenOwner();
        if (levelIdentity == nextLevelIdentity) {
            retryCurrentPublication();
            return;
        }
        closeTerrainPipeline();
        detachedPublisher = null;
        levelIdentity = nextLevelIdentity;
        if (nextLevelIdentity == null) {
            worldLedger.detachWorld();
            detachedPublisher = createDetachedPublisher();
            detachedPublisher.publishPending();
        } else {
            worldLedger.attachWorld();
            terrainPipeline = new McTerrainCompilePipeline(
                    ownerThread, worldLedger, renderer, terrainLimits
            );
            terrainPipeline.publishPending();
        }
    }

    void onResourceReloadCompleted() {
        requireOpenOwner();
        if (levelIdentity != null) {
            worldLedger.resourceReloadCompleted();
            requireTerrainPipeline().publishPending();
        }
    }

    void onTerrainMembership(McTerrainMembershipDelta delta) {
        requireOpenOwner();
        if (levelIdentity == null) {
            throw new IllegalStateException("terrain membership arrived without an attached ClientLevel");
        }
        McTerrainMembershipReducer.apply(delta, worldLedger);
    }

    McTerrainResyncBatch beginTerrainExtraction() {
        requireOpenOwner();
        return requireTerrainPipeline().beginExtraction();
    }

    McTerrainPipelineCycleReport onTerrainSourceCapture(McTerrainSourceCaptureResult capture) {
        requireOpenOwner();
        return requireTerrainPipeline().acceptCapture(
                Objects.requireNonNull(capture, "capture")
        );
    }

    @Override
    public void close() {
        requireOwnerThread();
        if (closed) {
            return;
        }
        closed = true;
        closeTerrainPipeline();
        detachedPublisher = null;
    }

    private McRendererWorldPublisher createDetachedPublisher() {
        McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions =
                new McCompileCompletionCoordinator<>(
                        worldLedger,
                        new McCompileCompletionMailbox<>(ownerThread, 1),
                        1
                );
        return new McRendererWorldPublisher(completions, renderer);
    }

    private void retryCurrentPublication() {
        if (terrainPipeline != null) {
            terrainPipeline.publishPending();
        } else if (detachedPublisher != null) {
            detachedPublisher.publishPending();
        }
    }

    private McTerrainCompilePipeline requireTerrainPipeline() {
        if (terrainPipeline == null || levelIdentity == null) {
            throw new IllegalStateException("terrain pipeline requires an attached ClientLevel");
        }
        return terrainPipeline;
    }

    private void closeTerrainPipeline() {
        if (terrainPipeline != null) {
            terrainPipeline.close();
            terrainPipeline = null;
        }
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("Minecraft bridge runtime accessed from non-owner thread");
        }
    }

    private void requireOpenOwner() {
        requireOwnerThread();
        if (closed) {
            throw new IllegalStateException("Minecraft bridge runtime is closed");
        }
    }
}
