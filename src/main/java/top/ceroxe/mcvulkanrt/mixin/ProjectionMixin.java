package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import net.minecraft.client.renderer.Projection;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

@Mixin(GameRenderer.class)
abstract class ProjectionMixin {
    @Shadow @Final private Projection hudProjection;
    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;", ordinal = 0), index = 0)
    private Matrix4f projection(Matrix4f projection) { TerrainBridge.projection(projection); return projection; }
    @Inject(method="renderItemInHand",at=@At("HEAD"))
    private void beginHands(CameraRenderState camera,float partial,Matrix4fc view,CallbackInfo ci) {
        TerrainBridge.handProjection(hudProjection.getMatrix(new Matrix4f()));TerrainBridge.beginHand(camera);
    }
    @Inject(method="renderItemInHand",at=@At("RETURN"))
    private void endHands(CallbackInfo ci) {TerrainBridge.endHand();}
}
