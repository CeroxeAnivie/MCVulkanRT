package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.runtime.ResourceReloadTracker;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Owns Minecraft client/world lifecycle facts and nothing else.
 *
 * <p>World identity, resource reload futures, model cache reset and WSI reset
 * used to live beside terrain queues in the observation runtime. Keeping them
 * together made a late reload or direct level-null teardown indistinguishable
 * from a terrain update. This owner turns them into explicit lifecycle edges
 * and advances the world-publication epoch only after the caller has reset all
 * terrain extraction owners.</p>
 */
final class MinecraftWorldLifecycleOwner {
    private final MinecraftLifecycleEpochs epochs = new MinecraftLifecycleEpochs();
    private final ResourceReloadTracker resourceReloads = new ResourceReloadTracker();

    boolean installWorld(ClientLevel level) {
        ClientLevel checked = Objects.requireNonNull(level, "level");
        if (!epochs.installWorld(checked)) {
            return false;
        }
        CompactSectionRenderRegion.worldChanged(checked);
        VanillaMaterialExtractor.resetWorldCaches();
        VanillaSubmitCaptureContext.resetClientCaches();
        return true;
    }

    boolean clearWorld() {
        if (!epochs.clearWorld()) {
            return false;
        }
        CompactSectionRenderRegion.clientLevelCleared();
        VanillaMaterialExtractor.resetWorldCaches();
        VanillaSubmitCaptureContext.resetClientCaches();
        return true;
    }

    boolean shutdownClient() {
        MinecraftLifecycleEpochs.Snapshot before = epochs.snapshot();
        if (!epochs.shutdown()) {
            return false;
        }
        if (before.activeWorld() != null) {
            CompactSectionRenderRegion.clientLevelCleared();
        }
        VanillaMaterialExtractor.resetClientCaches();
        VanillaModelMaterialResolver.resetClientCaches();
        VanillaSubmitCaptureContext.resetClientCaches();
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        resourceReloads.resetClient();
        return true;
    }

    void observeResourceReload(CompletableFuture<Void> reload) {
        resourceReloads.observe(Objects.requireNonNull(reload, "reload"));
    }

    ResourceReloadCommit applyCompletedResourceReloads() {
        long completedGenerations = resourceReloads.drainSuccessfulGenerations();
        if (epochs.completeResourceReload(completedGenerations)) {
            VanillaMaterialExtractor.resourcesReloaded();
            VanillaModelMaterialResolver.resetClientCaches();
            VanillaSubmitCaptureContext.resetClientCaches();
            return new ResourceReloadCommit(true, completedGenerations, epochs.snapshot().resourceEpoch());
        }
        return new ResourceReloadCommit(false, 0L, epochs.snapshot().resourceEpoch());
    }

    MinecraftLifecycleEpochs.Snapshot snapshot() {
        return epochs.snapshot();
    }

    record ResourceReloadCommit(boolean applied, long completedGenerations, long resourceEpoch) {
        ResourceReloadCommit {
            if (completedGenerations < 0L || resourceEpoch <= 0L
                    || applied != (completedGenerations > 0L)) {
                throw new IllegalArgumentException("resource reload commit is inconsistent");
            }
        }
    }
}
