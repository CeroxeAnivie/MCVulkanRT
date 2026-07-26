package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Captures the extracted lightmap primitives without retaining mutable render-state objects. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$afterFrameExtraction(
            DeltaTracker deltaTracker,
            boolean advanceGameTime,
            CallbackInfo callback
    ) {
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
