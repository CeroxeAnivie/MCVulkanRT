package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(FluidRenderer.class)
abstract class FluidBoundaryMixin {
    @Inject(method="tesselate",at=@At("HEAD"))
    private void fluid(BlockAndTintGetter level,BlockPos pos,FluidRenderer.Output output,BlockState block,FluidState fluid,CallbackInfo ci){
        var capture=LiquidBoundaryCapture.fluid();
        capture.rasterOnly=fluid.is(FluidTags.WATER);
        if(WaterMediumGeometry.ENABLED&&capture.rasterOnly){
            WaterMediumGeometry.waterCell(pos.getX()&15,pos.getY()&15,pos.getZ()&15,fluid.getHeight(level,pos));
            WaterMediumGeometry.captureContinuations(level,pos);
        }
        capture.profile=capture.rasterOnly?null:LiquidOptics.profile(fluid);
        capture.flowX=capture.flowZ=capture.topInset=0;capture.blockY=pos.getY()&15;
    }
    // Capture the joined height locals before vanilla subtracts polygon offsets. The slot order
    // is NE, NW, SE, SW in 26.2; the unit-top triangulation uses NW, SW, SE, NE.
    @Inject(method="tesselate",at=@At(value="INVOKE",target="Lnet/minecraft/core/BlockPos;getX()I",ordinal=0))
    private void waterTopHeights(BlockAndTintGetter level,BlockPos pos,FluidRenderer.Output output,BlockState block,
            FluidState fluid,CallbackInfo ci,@Local(index=29) float ne,@Local(index=30) float nw,
            @Local(index=31) float se,@Local(index=32) float sw){
        if(WaterMediumGeometry.ENABLED&&LiquidBoundaryCapture.fluid().rasterOnly)
            WaterMediumGeometry.cornerHeights(pos.getX()&15,pos.getY()&15,pos.getZ()&15,nw,sw,se,ne);
    }
    @Redirect(method="tesselate",at=@At(value="INVOKE",target="Lnet/minecraft/world/level/material/FluidState;getFlow(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;"))
    private net.minecraft.world.phys.Vec3 flow(FluidState fluid,net.minecraft.world.level.BlockGetter level,BlockPos pos){
        var flow=fluid.getFlow(level,pos);var capture=LiquidBoundaryCapture.fluid();
        // Vanilla only asks for flow in this method after the top passes its occlusion test.
        if(WaterMediumGeometry.ENABLED&&capture.rasterOnly)
            WaterMediumGeometry.rasterTop(pos.getX()&15,pos.getY()&15,pos.getZ()&15);
        if(capture.profile!=null){capture.flowX=(float)flow.x;capture.flowZ=(float)flow.z;}
        return flow;
    }
    // Capture the outward face once. Vanilla may emit its reverse a second time for drawing.
    @Inject(method="addFace",at=@At("HEAD"))
    private void boundary(VertexConsumer builder,float x0,float y0,float z0,float u0,float v0,
            float x1,float y1,float z1,float u1,float v1,float x2,float y2,float z2,float u2,float v2,
            float x3,float y3,float z3,float u3,float v3,int color,int light,boolean back,CallbackInfo ci){
        var capture=LiquidBoundaryCapture.fluid();
        if(capture.rasterOnly){
            if(builder instanceof com.mojang.blaze3d.vertex.BufferBuilder buffer)
                ((TerrainSurfaceFlags.Writer)buffer).mcvulkanrt$rasterOnlyQuads(((BufferBuilderAccess)buffer).mcvulkanrt$vertices()/4,back?2:1);
            return;
        }
        if(capture.profile==null)return;
        if(capture.profile.emissive()&&builder instanceof com.mojang.blaze3d.vertex.BufferBuilder buffer){
            ((TerrainSurfaceFlags.Writer)buffer).mcvulkanrt$emissiveVertices(((BufferBuilderAccess)buffer).mcvulkanrt$vertices(),back?8:4);
        }
        float normalY=(z1-z0)*(x2-x0)-(x1-x0)*(z2-z0);
        if(normalY>.000001f)capture.topInset=.001f;
        LiquidBoundaryCapture.face(capture.profile,capture.flowX,capture.flowZ,capture.blockY,capture.topInset,
                x0,y0,z0,u0,v0,x1,y1,z1,u1,v1,x2,y2,z2,u2,v2,x3,y3,z3,u3,v3,color,light);
    }
}
