package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;

import java.util.Objects;

/** Owns the material upload paired with one asynchronously built world TLAS. */
record PendingWorldSceneBind(
        RtWorldTlasCache.WorldTlasUpdate worldTlasUpdate,
        RtSceneMaterialTable.PendingUpload materialUpload,
        String bindReason,
        boolean urgentWorldSceneBind
) implements AutoCloseable {
    PendingWorldSceneBind {
        worldTlasUpdate = Objects.requireNonNull(worldTlasUpdate, "worldTlasUpdate");
        materialUpload = Objects.requireNonNull(materialUpload, "materialUpload");
        bindReason = Objects.requireNonNull(bindReason, "bindReason");
    }

    String bindReason(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        return bindReason;
    }

    @Override
    public void close() {
        materialUpload.close();
    }
}
