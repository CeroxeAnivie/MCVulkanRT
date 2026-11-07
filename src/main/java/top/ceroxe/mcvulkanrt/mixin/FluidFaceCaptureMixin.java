package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.block.FluidRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.TerrainFaceCopies;

/** Borrow MC's already resolved tint before cardinal shading; raster output stays unchanged. */
@Mixin(FluidRenderer.class)
abstract class FluidFaceCaptureMixin {
    @WrapOperation(method="tesselate",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/block/FluidRenderer;addFace(Lcom/mojang/blaze3d/vertex/VertexConsumer;FFFFFFFFFFFFFFFFFFFFIIZ)V"),require=3)
    private void capture(FluidRenderer renderer,VertexConsumer output,float x0,float y0,float z0,float u0,float v0,
            float x1,float y1,float z1,float u1,float v1,float x2,float y2,float z2,float u2,float v2,
            float x3,float y3,float z3,float u3,float v3,int color,int light,boolean doubleSided,
            Operation<Void> original,@Local(name="tintColor") int tintColor) {
        if(output instanceof TerrainFaceCopies.Buffer capture)capture.mcvulkanrt$fluidFace(tintColor,color,doubleSided);
        original.call(renderer,output,x0,y0,z0,u0,v0,x1,y1,z1,u1,v1,x2,y2,z2,u2,v2,x3,y3,z3,u3,v3,
                color,light,doubleSided);
    }
}
