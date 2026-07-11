package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.EndFlashState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Replays Minecraft's CPU-only sky extraction when RT owns the visible world pass.
 *
 * <p>In vanilla 26.2, {@code LevelExtractor} only calls
 * {@code SkyRenderer.extractRenderState} after {@code LevelRenderer} has created
 * a {@code SkyRenderer}. RT replacement can cancel the level render before that
 * GPU-backed renderer exists, which leaves {@link SkyRenderState} reset to
 * {@code NONE}. This helper intentionally mirrors the data extraction part
 * without constructing any vanilla GPU buffers, so sky facts keep vanilla
 * lifetime while render ownership stays in the RT backend.</p>
 */
public final class VanillaSkyRenderStateExtractor {
    private static final float DEGREES_TO_RADIANS = (float) Math.PI / 180.0F;

    private VanillaSkyRenderStateExtractor() {
    }

    public static boolean fillMissingSkyState(
            ClientLevel level,
            float partialTicks,
            Camera camera,
            SkyRenderState state
    ) {
        if (level == null || camera == null || state == null || state.skybox != DimensionType.Skybox.NONE) {
            return false;
        }
        return fillSkyState(level, partialTicks, camera, state);
    }

    static boolean fillSkyState(
            ClientLevel level,
            float partialTicks,
            Camera camera,
            SkyRenderState state
    ) {
        if (level == null || camera == null || state == null) {
            return false;
        }

        DimensionType.Skybox skybox = level.dimensionType().skybox();
        state.skybox = skybox == null ? DimensionType.Skybox.NONE : skybox;
        if (state.skybox == DimensionType.Skybox.NONE) {
            return false;
        }

        if (state.skybox == DimensionType.Skybox.END) {
            EndFlashState endFlashState = level.endFlashState();
            if (endFlashState != null) {
                state.endFlashIntensity = endFlashState.getIntensity(partialTicks);
                state.endFlashXAngle = endFlashState.getXAngle();
                state.endFlashYAngle = endFlashState.getYAngle();
            }
            return true;
        }

        EnvironmentAttributeProbe attributeProbe = camera.attributeProbe();
        state.sunAngle = attributeProbe.getValue(EnvironmentAttributes.SUN_ANGLE, partialTicks).floatValue()
                * DEGREES_TO_RADIANS;
        state.moonAngle = attributeProbe.getValue(EnvironmentAttributes.MOON_ANGLE, partialTicks).floatValue()
                * DEGREES_TO_RADIANS;
        state.starAngle = attributeProbe.getValue(EnvironmentAttributes.STAR_ANGLE, partialTicks).floatValue()
                * DEGREES_TO_RADIANS;
        state.rainBrightness = 1.0F - level.getRainLevel(partialTicks);
        state.starBrightness = attributeProbe.getValue(EnvironmentAttributes.STAR_BRIGHTNESS, partialTicks).floatValue();
        state.sunriseAndSunsetColor =
                attributeProbe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, partialTicks);
        state.moonPhase = attributeProbe.getValue(EnvironmentAttributes.MOON_PHASE, partialTicks);
        state.skyColor = attributeProbe.getValue(EnvironmentAttributes.SKY_COLOR, partialTicks);
        state.shouldRenderDarkDisc = shouldRenderDarkDisc(level, partialTicks);
        return true;
    }

    private static boolean shouldRenderDarkDisc(ClientLevel level, float partialTicks) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft == null ? null : minecraft.player;
        if (player == null) {
            return false;
        }
        return player.getEyePosition(partialTicks).y - level.getLevelData().getHorizonHeight(level) < 0.0D
                && !player.isUnderWater();
    }
}
