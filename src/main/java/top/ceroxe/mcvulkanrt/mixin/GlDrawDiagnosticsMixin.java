package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.diagnostics.GlDrawFlight;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;

@Mixin(targets="com.mojang.blaze3d.opengl.GlCommandEncoder")
abstract class GlDrawDiagnosticsMixin {
    @Inject(method="drawFromBuffers",at=@At("HEAD"))
    private void drawBegin(@Coerce Object pass,int base,int first,int count,IndexType type,GlRenderPipeline pipeline,int copies,int firstCopy,CallbackInfo ci) {
        if(!RenderCosts.deep())return;
        var access=(GlRenderPassAccess)pass;
        GlDrawFlight.begin(pipeline,access.mcvulkanrt$indexBuffer(),access.mcvulkanrt$vertexBuffers(),type,base,first,count,copies,firstCopy);
    }
    @Inject(method="drawFromBuffers",at=@At("RETURN"))
    private void drawEnd(@Coerce Object pass,int base,int first,int count,IndexType type,GlRenderPipeline pipeline,int copies,int firstCopy,CallbackInfo ci) {
        if(RenderCosts.deep())GlDrawFlight.end();
    }
}
