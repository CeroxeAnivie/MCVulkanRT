package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(ModelPart.class)
abstract class ModelPartCaptureMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;
    @Unique private boolean mcvulkanrt$rigid;
    @Inject(method="compile",at=@At("HEAD"))
    private void before(PoseStack.Pose pose,VertexConsumer consumer,int light,int overlay,int color,CallbackInfo ci){
        mcvulkanrt$rigid=ModelPartGeometry.capture((ModelPart)(Object)this,cubes,pose,color);
        if(mcvulkanrt$rigid)RigidFeatureCapture.beginRigid();
    }
    @Inject(method="compile",at=@At("RETURN"))
    private void after(PoseStack.Pose pose,VertexConsumer consumer,int light,int overlay,int color,CallbackInfo ci){
        if(mcvulkanrt$rigid)RigidFeatureCapture.endRigid();
        mcvulkanrt$rigid=false;
    }
}
