package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.WindowRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtMinecraftReplayEnvironmentExporter;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.environment.MinecraftFrameEnvironmentAdapter;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentMapper;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameLightmapCompiler;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;

/** Exports frame environment after level rendering and before hand/screen/GUI overlays. */
@Mixin(GameRenderer.class)
abstract class CaptureFirstGameRendererMixin {
    @Unique
    private final RtFrameLightmapCompiler mcvulkanrt$lightmaps = new RtFrameLightmapCompiler();

    @Shadow
    public abstract GameRenderState gameRenderState();

    /** Publishes the complete extracted environment after LevelExtractor has finished its frame. */
    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$submitProviderEnvironment(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
        if (!RtRendererApiSceneRuntime.providerEnabled()) return;
        RtPresentationRuntime.maintenance();
        if (!advanceGameTime) return;
        GameRenderState game = gameRenderState();
        WindowRenderState window = game.windowRenderState;
        if (window.isMinimized || window.width <= 0 || window.height <= 0) {
            RtRendererApiSceneRuntime.rejectFrameInput("windowNotRenderable");
            return;
        }
        try {
            Camera camera = ((GameRenderer) (Object) this).mainCamera();
            RtFrameEnvironmentSnapshot snapshot = MinecraftFrameEnvironmentAdapter.capture(
                    game, deltaTracker, camera, window.width, window.height
            );
            if (snapshot == null) {
                RtRendererApiSceneRuntime.rejectFrameInput("environmentNotReady");
                return;
            }
            RtFrameEnvironmentMapper.Mapped mapped =
                    RtFrameEnvironmentMapper.map(snapshot, mcvulkanrt$lightmaps);
            // Environment publication is independent from scene-resource publication. Frame-only
            // changes therefore cannot manufacture a scene transaction or reopen a legacy scope.
            RtRendererApiSceneRuntime.submitFrame(
                    mapped.width(), mapped.height(), mapped.camera(),
                    mapped.environment(), mapped.lightmap(), mapped.fog(), mapped.depthProjection(),
                    mapped.levelEpoch(), mapped.revision()
            );
        } catch (RuntimeException failure) {
            RtRendererApiSceneRuntime.rejectFrameInput(failure.getClass().getSimpleName());
        }
    }

    @Inject(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;FLorg/joml/Matrix4fc;)V"
            )
    )
    private void mcvulkanrt$captureVanillaWorldLayer(
            DeltaTracker deltaTracker,
            CallbackInfo callback
    ) {
        RtMinecraftReplayEnvironmentExporter.dumpIfConfigured(gameRenderState());
    }
}
