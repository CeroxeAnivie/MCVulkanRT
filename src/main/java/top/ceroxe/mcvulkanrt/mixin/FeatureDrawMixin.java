package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;

@Mixin(StagedVertexBuffer.Draw.class)
abstract class FeatureDrawMixin implements FeatureDraw {
    @Unique private RenderType mcvulkanrt$type;
    @Override public void mcvulkanrt$renderType(RenderType type) { mcvulkanrt$type = type; }
    @Override public RenderType mcvulkanrt$renderType() { return mcvulkanrt$type; }
    @Inject(method = "append", at = @At("HEAD"))
    private void capture(MeshData mesh, CallbackInfo ci) {
        top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.vertices(mesh);
        if (mcvulkanrt$type != null) FeatureGeometry.capture(mcvulkanrt$type, mesh);
    }
}
