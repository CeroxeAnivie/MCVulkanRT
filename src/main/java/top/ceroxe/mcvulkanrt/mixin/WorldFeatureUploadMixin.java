package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.bridge.WorldFeatureUpload;

@Mixin(FeatureRenderDispatcher.class)
abstract class WorldFeatureUploadMixin implements WorldFeatureUpload {
    @Unique private SubmitNodeStorage mcvulkanrt$worldNodes;
    @Unique private Runnable mcvulkanrt$ready;

    @Override public void mcvulkanrt$beforeUpload(SubmitNodeStorage nodes, Runnable ready) {
        mcvulkanrt$worldNodes = nodes;
        mcvulkanrt$ready = ready;
    }

    @WrapOperation(method = "prepareFrameWithContext", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/StagedVertexBuffer;upload()V"))
    private void prepareWorldBeforeUpload(StagedVertexBuffer vertices, Operation<Void> upload,
            @Local(argsOnly = true) SubmitNodeStorage nodes) {
        if (mcvulkanrt$ready != null && nodes == mcvulkanrt$worldNodes) {
            var ready = mcvulkanrt$ready;
            mcvulkanrt$beforeUpload(null, null);
            // append() captures the last entity mesh and equipment light. upload() subsequently
            // sees an empty builder and runs the ordinary packing, sorting and GPU copies.
            var worldVertices = (WorldFeatureUpload.Vertices) vertices;
            worldVertices.mcvulkanrt$finishVertices();
            ready.run();
            worldVertices.mcvulkanrt$sortWorldTranslucency(RenderSettings.ENTITY_TRANSLUCENT_SORTING.enabled());
            try {
                upload.call(vertices);
            } finally {
                worldVertices.mcvulkanrt$sortWorldTranslucency(false);
            }
            return;
        }
        upload.call(vertices);
    }
}
