package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.VanillaEntityRenderStateAdapter;
import top.ceroxe.mcvulkanrt.bridge.VanillaItemRenderStateAdapter;
import top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext;
import top.ceroxe.mcvulkanrt.bridge.RtModelCaptureSubmitCollector;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

@Mixin(value = EntityRenderDispatcher.class, remap = false)
public abstract class EntityRenderDispatcherMixin {
    @Inject(
            method = "extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$captureExtractedEntity(
            Entity entity,
            float partialTicks,
            CallbackInfoReturnable<EntityRenderState> callbackInfo
    ) {
        EntityRenderState state = callbackInfo.getReturnValue();
        if (state instanceof ItemEntityRenderState itemState) {
            java.util.List<DynamicRenderScene.DynamicPrimitive> itemPrimitives =
                    VanillaItemRenderStateAdapter.primitives(Integer.toUnsignedLong(entity.getId()), itemState);
            if (!itemPrimitives.isEmpty()) {
                for (DynamicRenderScene.DynamicPrimitive primitive : itemPrimitives) {
                    RenderObservationHooks.dynamicPrimitive(primitive);
                }
                return;
            }
        }
        DynamicRenderScene.DynamicPrimitive primitive = VanillaEntityRenderStateAdapter.primitive(
                entity,
                state
        );
        if (primitive != null) {
            VanillaSubmitCaptureContext.registerEntity(
                    state,
                    Integer.toUnsignedLong(entity.getId()),
                    primitive
            );
        }
    }

    @Redirect(
            method = "submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
            ),
            remap = false
    )
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void mcvulkanrt$captureEntitySubmit(
            EntityRenderer renderer,
            EntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector submitNodeCollector,
            CameraRenderState camera
    ) {
        try (VanillaSubmitCaptureContext.CaptureSession session =
                     VanillaSubmitCaptureContext.open(state, camera)) {
            /*
             * Once RT has committed a front, raster feature phases are no
             * longer consumers of entity models. Preserve vanilla's submit
             * evaluation but route it to the persistent RT owner stream before
             * SubmitNodeStorage can construct transient feature phases.
             */
            SubmitNodeCollector target = RenderObservationHooks.renderReplacementOwnsWorldTail()
                    ? RtModelCaptureSubmitCollector.INSTANCE
                    : submitNodeCollector;
            renderer.submit(state, poseStack, target, camera);
            session.commit();
        }
    }
}
