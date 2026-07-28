package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.WindowRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameRuntime;
import top.ceroxe.mcvulkanrt.integration.environment.MinecraftFrameEnvironmentAdapter;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;

/** Captures the extracted lightmap primitives without retaining mutable render-state objects. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "render", at = @At("RETURN"))
    private void mcvulkanrt$afterRender(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
        // A minimized/aborted world render may never enter LevelRenderer.submitFeatures.
        // Never carry that half-frame into the next extraction cycle.
        MinecraftActorRenderStateAdapter.abortFrame();
        MinecraftTransientRenderStateAdapter.abortFrame();
        RtFrameRuntime.abortStaged();
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$afterFrameExtraction(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
        // Fence retirement must continue while the surface is minimized or temporarily invalid;
        // otherwise CPU-completion-only leases could pin Provider frame slots indefinitely.
        RtPresentationRuntime.maintenance();
        McAuthorityObservers.maintainAtRenderFrame();
        if (!advanceGameTime || minecraft.level == null || !minecraft.isGameLoadFinished()) return;

        GameRenderState game = ((GameRenderer) (Object) this).gameRenderState();
        LightmapRenderState lightmap = game.lightmapRenderState;
        Vector3fc blockTint = lightmap.blockLightTint;
        Vector3fc skyColor = lightmap.skyLightColor;
        Vector3fc ambient = lightmap.ambientColor;
        emit(
                McAuthorityEventType.FRAME_LIGHTMAP_COLORS,
                lightmap.needsUpdate ? 1 : 0,
                packFloats(lightmap.blockFactor, blockTint.x()),
                packFloats(blockTint.y(), blockTint.z()),
                packFloats(lightmap.skyFactor, skyColor.x()),
                packFloats(skyColor.y(), skyColor.z()),
                packFloats(ambient.x(), ambient.y()),
                packFloats(ambient.z(), 0.0f),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );

        Vector3fc nightVisionColor = lightmap.nightVisionColor;
        emit(
                McAuthorityEventType.FRAME_LIGHTMAP_EFFECTS,
                lightmap.needsUpdate ? 1 : 0,
                packFloats(lightmap.brightness, lightmap.darknessEffectScale),
                packFloats(lightmap.nightVisionEffectIntensity, nightVisionColor.x()),
                packFloats(nightVisionColor.y(), nightVisionColor.z()),
                packFloats(lightmap.bossOverlayWorldDarkening, 0.0f),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );

        WindowRenderState window = game.windowRenderState;
        if (!window.isMinimized && window.width > 0 && window.height > 0) {
            Camera camera = ((GameRenderer) (Object) this).mainCamera();
            Vec3 position = camera.position();
            Vector3fc forward = camera.forwardVector();
            Vector3fc up = camera.upVector();
            Vector3fc left = camera.leftVector();
            CameraRenderState cameraState = game.levelRenderState.cameraRenderState;
            // A level can become visible to extract one frame before Camera.update() has produced
            // a projection. Camera#getFov is zero in that state; admitting it would poison the G9
            // gate with an invalid request instead of waiting for the first authoritative camera.
            if (!cameraState.initialized) return;
            float verticalFovDegrees = camera.getFov();
            // Camera.update() marks the camera initialized before the first tick has necessarily
            // advanced its FOV modifier from the JVM zero value. This zero-degree projection is a
            // vanilla transition sentinel, not a renderable frame and not permission to invent a
            // fallback FOV. Admission starts once vanilla publishes a finite perspective.
            if (!Float.isFinite(verticalFovDegrees)
                    || verticalFovDegrees <= 0.0F || verticalFovDegrees >= 180.0F) return;
            RtFrameEnvironmentSnapshot environment = MinecraftFrameEnvironmentAdapter.capture(
                    game, deltaTracker, camera, window.width, window.height
            );
            if (environment == null) return;
            RtFrameRuntime.stage(environment);
        }
    }

    private static void emit(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        McAuthorityObservers.emit(
                type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
    }

    private static long packFloats(float high, float low) {
        return ((long) Float.floatToRawIntBits(high) << Integer.SIZE)
                | Integer.toUnsignedLong(Float.floatToRawIntBits(low));
    }
}
