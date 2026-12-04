package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.TerrainDrawCullingGameTest;
import top.ceroxe.mcvulkanrt.VisibleTextureAnimationsGameTest;

@Mixin(LevelRenderer.class)
abstract class TerrainDrawCullingProbeMixin {
    @Inject(method = "prepareChunkRenders", at = @At("RETURN"))
    private void countDraws(CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        TerrainDrawCullingGameTest.countDraws(cir.getReturnValue());
    }

    @Inject(method = "render", at = @At("RETURN"), order = 2000)
    private void captureWorld(CallbackInfo ci) {
        TerrainDrawCullingGameTest.captureWorld();
        VisibleTextureAnimationsGameTest.captureWorld();
    }
}
