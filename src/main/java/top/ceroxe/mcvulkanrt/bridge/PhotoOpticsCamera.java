package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import top.ceroxe.mcvulkanrt.RenderStatus;

/** Latches the lens when the main camera builds its perspective, before terrain culling. */
public final class PhotoOpticsCamera {
    private static PhotoOpticsLens captured = PhotoOpticsLens.OFF;

    private PhotoOpticsCamera() { }

    public static float capture(Camera camera, float vanillaFov) {
        var mc = Minecraft.getInstance();
        if (camera != mc.gameRenderer.mainCamera()) return vanillaFov;
        var lens = PhotoOpticsLens.selected();
        captured = lens != PhotoOpticsLens.OFF && eligible(mc, camera) ? lens : PhotoOpticsLens.OFF;
        return captured.worldFov(vanillaFov);
    }

    static PhotoOpticsLens capturedLens() { return captured; }

    private static boolean eligible(Minecraft mc, Camera camera) {
        // RT success is only known after the opaque pass. Do not change the camera during warmup or fallback.
        if (!TerrainBridge.worldPresented() || RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE
                || mc.level == null || !camera.isInitialized() || camera.isPanoramicMode()) return false;
        if (!airView(mc.level.dimensionType().skybox(), camera.getFluidInCamera())
                || mc.gui.hud.getBossOverlay().shouldCreateWorldFog()) return false;
        if (camera.entity() instanceof LivingEntity living
                && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS))) return false;
        // CameraRenderState and LiquidMedia.begin have not run yet. Check the *current* eye, including modded fluids.
        var pos = camera.blockPosition();
        var fluid = mc.level.getFluidState(pos);
        if (!fluid.isEmpty() && camera.position().y < pos.getY() + fluid.getHeight(mc.level, pos)) return false;
        var target = mc.gameRenderer.mainRenderTarget();
        return target.getDepthTextureView() != null && target.getColorTexture().getFormat() == GpuFormat.RGBA8_UNORM;
    }

    static boolean airView(DimensionType.Skybox skybox, FogType fog) {
        return skybox == DimensionType.Skybox.OVERWORLD && (fog == FogType.NONE || fog == FogType.ATMOSPHERIC);
    }
}
