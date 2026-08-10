package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureReporter;

/** Records render-config invalidation and immutable per-frame camera/environment primitives. */
@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
    @Shadow
    private ClientLevel level;

    @Shadow
    private LevelRenderState levelRenderState;

    @Inject(
            method = "setLevel",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;level:Lnet/minecraft/client/multiplayer/ClientLevel;",
                    opcode = Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$afterLevelAssignment(ClientLevel newLevel, CallbackInfo callback) {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureReporter.reset();
        McAuthorityObservers.emitLevelChanged(newLevel == null ? 0 : 1);
    }

    @Inject(method = "allChanged", at = @At("RETURN"))
    private void mcvulkanrt$afterRenderConfigInvalidation(CallbackInfo callback) {
        if (level == null) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.RENDER_CONFIG_INVALIDATED,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }

    @Inject(method = "extract", at = @At("HEAD"))
    private void mcvulkanrt$beforeActorFrame(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callback
    ) {
        RtTerrainCaptureRuntime.beginFrame();
        MinecraftActorRenderStateAdapter.beginFrame(
                level != null && level.dimensionType().cardinalLightType()
                        == CardinalLighting.Type.NETHER
        );
        Vec3 cameraPosition = camera.position();
        MinecraftTransientRenderStateAdapter.beginFrame(
                cameraPosition.x(), cameraPosition.y(), cameraPosition.z()
        );
    }

    @Inject(method = "extractEntity", at = @At("RETURN"))
    private void mcvulkanrt$afterVisibleEntity(
            Entity entity,
            float partialTick,
            CallbackInfoReturnable<EntityRenderState> callback
    ) {
        EntityRenderState state = callback.getReturnValue();
        if (state != null) MinecraftActorRenderStateAdapter.captureVisible(entity, state);
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$afterFrameEnvironment(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callback
    ) {
        Vec3 position = camera.position();
        emit(
                McAuthorityEventType.FRAME_CAMERA,
                camera.getFluidInCamera().ordinal(),
                levelRenderState.gameTime,
                0L,
                Double.doubleToRawLongBits(position.x()),
                Double.doubleToRawLongBits(position.y()),
                Double.doubleToRawLongBits(position.z()),
                Float.floatToRawIntBits(deltaPartialTick),
                Float.floatToRawIntBits(camera.xRot()),
                Float.floatToRawIntBits(camera.yRot())
        );

        CameraRenderState cameraState = levelRenderState.cameraRenderState;
        if (cameraState.initialized) {
            float[] viewProjection = new Matrix4f(cameraState.projectionMatrix)
                    .mul(cameraState.viewRotationMatrix)
                    .get(new float[16]);
            RtTerrainCaptureRuntime.captureCamera(
                    viewProjection, position.x(), position.y(), position.z()
            );
        }
        RtTerrainCaptureReporter.reportIfDue();
        FogData fog = cameraState.fogData;
        emit(
                McAuthorityEventType.FRAME_FOG,
                cameraState.fogType.ordinal(),
                packFloats(fog.environmentalStart, fog.renderDistanceStart),
                packFloats(fog.environmentalEnd, fog.renderDistanceEnd),
                packFloats(fog.skyEnd, fog.cloudEnd),
                packFloats(fog.color.x(), fog.color.y()),
                packFloats(fog.color.z(), fog.color.w()),
                packFloats(cameraState.hudFov, cameraState.depthFar),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );

        SkyRenderState sky = levelRenderState.skyRenderState;
        int skyFlags = sky.skybox.ordinal()
                | (sky.shouldRenderDarkDisc ? 1 << 8 : 0)
                | (sky.moonPhase.ordinal() << 16);
        emit(
                McAuthorityEventType.FRAME_SKY,
                skyFlags,
                levelRenderState.gameTime,
                packFloats(sky.sunAngle, sky.moonAngle),
                packFloats(sky.starAngle, sky.rainBrightness),
                packFloats(sky.starBrightness, sky.endFlashIntensity),
                packFloats(sky.endFlashXAngle, sky.endFlashYAngle),
                packInts(sky.sunriseAndSunsetColor, sky.skyColor),
                packInts(levelRenderState.cloudColor, Float.floatToRawIntBits(levelRenderState.cloudHeight)),
                McAuthorityObservers.UNUSED
        );

        WeatherRenderState weather = levelRenderState.weatherRenderState;
        emit(
                McAuthorityEventType.FRAME_WEATHER,
                weather.radius,
                levelRenderState.gameTime,
                packFloats(weather.intensity, 0.0f),
                weather.rainColumns.size(),
                weather.snowColumns.size(),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
        MinecraftTransientRenderStateAdapter.captureExtraction(levelRenderState);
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
        return packInts(Float.floatToRawIntBits(high), Float.floatToRawIntBits(low));
    }

    private static long packInts(int high, int low) {
        return ((long) high << Integer.SIZE) | Integer.toUnsignedLong(low);
    }
}
