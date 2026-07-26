package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    private SectionRenderDispatcher sectionRenderDispatcher;

    @Shadow
    private ViewArea viewArea;

    /**
     * Replaces the raster-owned compile submission boundary. Minecraft still
     * extracts authoritative dirty regions; the bridge owns all subsequent
     * scheduling and scene publication.
     */
    @Inject(method = "compileSections", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$scheduleSections(CameraRenderState camera, CallbackInfo callback) {
        if (sectionRenderDispatcher != null && viewArea != null) {
            SectionCompiler compiler = ((SectionRenderDispatcherAccessor) sectionRenderDispatcher)
                    .mcvulkanrt$getSectionCompiler();
            MinecraftRtBridge.scheduleSectionUpdates(
                    levelRenderState.sectionUpdateRenderStates,
                    compiler,
                    camera,
                    viewArea
            );
        }
        callback.cancel();
    }
}
