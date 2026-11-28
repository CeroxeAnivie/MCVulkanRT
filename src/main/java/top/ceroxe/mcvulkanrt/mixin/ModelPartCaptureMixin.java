package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.model.geom.ModelPart;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.*;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(ModelPart.class)
abstract class ModelPartCaptureMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;
    @WrapMethod(method="compile")
    private void capture(PoseStack.Pose pose,VertexConsumer consumer,int light,int overlay,int color,Operation<Void> original){
        boolean rigid=ModelPartGeometry.capture((ModelPart)(Object)this,cubes,pose,color);
        if(rigid&&ModelPartGeometry.shadowOutput(consumer))return;
        if(rigid)RigidFeatureCapture.beginRigid();
        try{original.call(pose,consumer,light,overlay,color);}
        finally{if(rigid)RigidFeatureCapture.endRigid();}
    }
}
