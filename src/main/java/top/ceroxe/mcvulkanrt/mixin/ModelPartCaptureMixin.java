package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(ModelPart.class)
abstract class ModelPartCaptureMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;
    @Unique private RigidModelMesh mcvulkanrt$mesh;
    @Unique private RigidFeatureCapture.Pending mcvulkanrt$pending;
    @Inject(method = "compile", at = @At("HEAD"))
    private void begin(PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color, CallbackInfo ci) {
        mcvulkanrt$pending=null;
        if (!RigidFeatureCapture.eligible(builder) || Boolean.getBoolean("mcvulkanrt.rigidCaptureDisabled")) return;
        if (mcvulkanrt$mesh==null) mcvulkanrt$mesh=new RigidModelMesh(cubes);
        mcvulkanrt$pending=RigidFeatureCapture.begin(builder,pose,mcvulkanrt$mesh,color);
    }
    @Inject(method = "compile", at = @At("RETURN"))
    private void end(PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color, CallbackInfo ci) {
        RigidFeatureCapture.end(mcvulkanrt$pending); mcvulkanrt$pending=null;
    }
}
