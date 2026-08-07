package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;

/**
 * Observes the final vanilla moving-block vertex stream. Submit-time state is insufficient:
 * {@link ModelBlockRenderer} resolves AO, tint and per-vertex light only while tessellating.
 */
@Mixin(MovingBlockFeatureRenderer.class)
abstract class MovingBlockFeatureRendererMixin {
    @Shadow @Final private PoseStack poseStack;

    @Inject(
            method = "buildGroup",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                            + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                            + "Lnet/minecraft/core/BlockPos;"
                            + "Lnet/minecraft/world/level/block/state/BlockState;"
                            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V",
                    shift = At.Shift.BEFORE
            )
    )
    private void mcvulkanrt$beginFinalMovingBlock(
            FeatureFrameContext context,
            List<MovingBlockFeatureRenderer.Submit> submits,
            CallbackInfo callback,
            @Local MovingBlockRenderState movingState,
            @Local MovingBlockFeatureRenderer.Submit submit
    ) {
        if (movingState == null || submit == null) {
            McAuthorityObservers.markTransientStateFailure();
            return;
        }
        MinecraftTransientRenderStateAdapter.beginFinalMovingBlock(
                movingState, poseStack.last().pose(), submit.outlineColor()
        );
    }

    @Inject(
            method = "buildGroup",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                            + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                            + "Lnet/minecraft/core/BlockPos;"
                            + "Lnet/minecraft/world/level/block/state/BlockState;"
                            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$endFinalMovingBlock(
            FeatureFrameContext context,
            List<MovingBlockFeatureRenderer.Submit> submits,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.endFinalMovingBlock(true);
    }

    @Inject(
            method = "putBakedQuad",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
                    shift = At.Shift.BEFORE
            )
    )
    private void mcvulkanrt$captureFinalMovingBlockQuad(
            PoseStack poseStack,
            float x,
            float y,
            float z,
            BakedQuad quad,
            QuadInstance instance,
            ChunkSectionLayer layer,
            int outlineColor,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordFinalMovingBlockQuad(
                x, y, z, quad, instance, layer, outlineColor
        );
    }
}
