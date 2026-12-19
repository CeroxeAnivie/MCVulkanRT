package top.ceroxe.mcvulkanrt;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.IntStream;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.bridge.CameraExposure;
import top.ceroxe.mcvulkanrt.mixin.VideoOptionAccess;
import top.ceroxe.mcvulkanrt.mixin.VideoTooltipAccess;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;
import top.ceroxe.mcvulkanrt.ui.visual.RowKind;

import static top.ceroxe.mcvulkanrt.RenderSettings.*;

/** The only mapping between logical graphics settings and the two persistence owners. */
final class GraphicsCatalog {
    private final GraphicsSession session;
    private String page, group;

    GraphicsCatalog(GraphicsSession session, Minecraft mc) {
        this.session = session;
        var o = mc.options;
        section("general", "essentials");
        add("renderDistance", o.renderDistance());
        add("simulationDistance", o.simulationDistance());
        add("framerateLimit", o.framerateLimit(), Options.UNLIMITED_FRAMERATE_CUTOFF);
        add("enableVsync", o.enableVsync(), false);
        section("general", "view");
        add("guiScale", o.guiScale());
        add("gamma", o.gamma());
        add("fov", o.fov());
        add("entityDistanceScaling", o.entityDistanceScaling());
        add("fullscreen", o.fullscreen());
        add("exclusiveFullscreen", o.exclusiveFullscreen());
        var window = mc.getWindow();
        var monitor = window.findBestMonitor();
        int count = monitor == null ? 0 : monitor.modeCount();
        session.add(new GraphicsOption<>(session, page, group, "fullscreenResolution",
                Component.translatable("options.fullscreen.resolution"), RowKind.STEPPER, 0, count,
                () -> monitor == null ? 0 : window.getPreferredFullscreenVideoMode().map(monitor::indexOfMode).orElse(-1) + 1,
                () -> 0, index -> window.setPreferredFullscreenVideoMode(index == 0 ? Optional.empty() : Optional.of(monitor.mode(index-1))),
                Function.identity(), Function.identity(), index -> index == 0 ? Component.translatable("options.fullscreen.current")
                        : videoMode(monitor.mode(index - 1)), _ -> Component.translatable("mcvulkanrt.tip.fullscreenResolution"), null, null));
        add("inactivityFpsLimit", o.inactivityFpsLimit());

        section("quality", "qualityGroup");
        add("graphicsPreset", o.graphicsPreset());
        // Keep existing OFF/FAST choices intact. The reset target matches MC 26.2's fresh installation.
        add("cloudStatus", o.cloudStatus(), CloudStatus.FANCY);
        add("cloudRange", o.cloudRange());
        add("particles", o.particles());
        add("ambientOcclusion", o.ambientOcclusion());
        add("biomeBlendRadius", o.biomeBlendRadius());
        add("cutoutLeaves", o.cutoutLeaves());
        add("improvedTransparency", o.improvedTransparency());
        add("entityShadows", o.entityShadows());
        add("weatherRadius", o.weatherRadius());
        section("quality", "texture");
        add("mipmapLevels", o.mipmapLevels());
        add("textureFiltering", o.textureFiltering());
        add("maxAnisotropyBit", o.maxAnisotropyBit());

        section("raytracing", "lighting");
        mod(RT, LOCAL_LIGHTS, DYNAMIC_LIGHTS, ITEM_LIGHTS, PARTICLE_LIGHTS, BEACON_LIGHTS, ENTITY_GEOMETRY, DIRECTIONAL_SPECULAR);
        section("raytracing", "shadows");
        mod(SHADOW_SCALE, SHADOW_RECONSTRUCTION, SUN_PENUMBRA, SUN_RADIUS, SHADOW_MOTION);
        section("materials", "media");
        mod(OPTICAL_DIFFUSE, PIXEL_TRANSMISSION, DIELECTRIC_RADIANCE, DIELECTRIC_REFINEMENT, LIQUID_MEDIA, LIQUID_SURFACE);
        section("materials", "atmosphere");
        mod(CINEMATIC_ATMOSPHERE, CLOUD_SPEED, CLOUD_OPACITY, WIND_SPEED, LOCAL_DIFFUSE_FILL, RAIN_SURFACE_FILM,
                WETNESS, ORE_GLOW, ORE_INTENSITY, BLOOM);
        section("camera", "lens");
        mod(PHOTO_LENS, PHOTO_FOCUS, LENS_BLUR, LENS_FALLOFF, LENS_FRINGE);
        section("camera", "exposure");
        mod(PHOTO_EXPOSURE, PHOTO_APERTURE, PHOTO_SHUTTER, PHOTO_ISO, PHOTO_COMPENSATION, PHOTO_METERING, ADAPTATION, PHOTO_TRAILS);
        section("camera", "film");
        mod(PHOTO_COLOR, PHOTO_DETAIL, PHOTO_RECORDING);
        section("performance", "chunks");
        mod(CHUNK_BUILD_THREADS, CHUNK_UPDATE_LATENCY);
        add("prioritizeChunkUpdates", o.prioritizeChunkUpdates());
        add("chunkSectionFadeInTime", o.chunkSectionFadeInTime());
        section("performance", "geometry");
        mod(ENTITY_OCCLUSION, ENTITY_TRANSLUCENT_SORTING, TERRAIN_TRANSLUCENT_SORTING, FOG_OCCLUSION, BLOCK_FACE_CULLING, VISIBLE_TEXTURE_ANIMATIONS);
        section("performance", "output");
        mod(FRAME_GENERATION);
        section("advanced", "interface");
        mod(STATUS_HUD);
        add("showAutosaveIndicator", o.showAutosaveIndicator());
        add("attackIndicator", o.attackIndicator());
        add("menuBackgroundBlurriness", o.menuBackgroundBlurriness());
        add("panoramaSpeed", o.panoramaSpeed());
        section("advanced", "effects");
        add("vignette", o.vignette());
        add("bobView", o.bobView());
        add("screenEffectScale", o.screenEffectScale());
        add("fovEffectScale", o.fovEffectScale());
        add("darknessEffectScale", o.darknessEffectScale());
        add("damageTiltStrength", o.damageTiltStrength());
        add("glintSpeed", o.glintSpeed());
        add("glintStrength", o.glintStrength());
        add("hideLightningFlash", o.hideLightningFlash());
        add("highContrastBlockOutline", o.highContrastBlockOutline());
        section("advanced", "compat");
        add("preferredGraphicsBackend", o.preferredGraphicsBackend());
        mod(COMPACT_LIGHTING, VANILLA_WATER);
        for (var key : RenderSettings.values()) session.require(key.key());
    }

    private static Component videoMode(com.mojang.blaze3d.platform.VideoMode mode) {
        return Component.translatable("options.fullscreen.entry", mode.getWidth(), mode.getHeight(), mode.getRefreshRate(),
                mode.getRedBits() + mode.getGreenBits() + mode.getBlueBits());
    }

    private void section(String page, String group) {
        this.page = page;
        this.group = group;
    }

    private void mod(RenderSettings... settings) {
        for (var s : settings) {
            var kind = s.isToggle() ? RowKind.TOGGLE : switch (s) {
                case SHADOW_SCALE -> RowKind.SEGMENTED;
                case PHOTO_LENS, PHOTO_FOCUS, PHOTO_EXPOSURE, PHOTO_METERING, PHOTO_COLOR, PHOTO_DETAIL,
                        PHOTO_RECORDING, CHUNK_UPDATE_LATENCY -> RowKind.STEPPER;
                default -> RowKind.SLIDER;
            };
            session.add(new GraphicsOption<>(session, page, group, s.key(), Component.translatable("mcvulkanrt.setting." + s.key()),
                     kind, s.min(), s.max(), s::savedValue, s::fallback, null, Function.identity(), Function.identity(),
                    v -> modValue(s, v), _ -> s == STATUS_HUD ? StatusHud.keyHint(true)
                            : Component.translatable("mcvulkanrt.tip." + s.key()), s, null));
        }
    }

    static Component modValue(RenderSettings s, int v) {
        if (s.isToggle()) return v == 0 ? CommonComponents.OPTION_OFF : CommonComponents.OPTION_ON;
        return switch (s) {
            case PHOTO_APERTURE -> Component.literal("f/" + CameraExposure.aperture(v));
            case PHOTO_SHUTTER -> Component.literal(v == 10 ? "1 s" : "1/" + CameraExposure.shutterDenominator(v) + " s");
            case PHOTO_ISO -> Component.literal("ISO " + CameraExposure.iso(v));
            case PHOTO_COMPENSATION -> Component.literal(CameraExposure.compensation(v) + " EV");
            case PHOTO_LENS, PHOTO_FOCUS, PHOTO_EXPOSURE, PHOTO_METERING, PHOTO_COLOR, PHOTO_DETAIL, PHOTO_RECORDING ->
                    Component.translatable("mcvulkanrt.camera." + s.key() + "." + v);
            case CHUNK_UPDATE_LATENCY -> Component.translatable("mcvulkanrt.latency." + ChunkUpdateLatency.fromId(v).key());
            case CHUNK_BUILD_THREADS -> v == 0 ? Component.translatable("mcvulkanrt.options.automatic") : Component.literal(String.valueOf(v));
            case SHADOW_SCALE -> Component.literal(v == 1 ? "1×" : "1/" + v);
            default -> Component.literal(v + "%");
        };
    }

    private <T> void add(String id, OptionInstance<T> option) {
        add(id, option, null);
    }

    @SuppressWarnings("unchecked")
    private <T> void add(String id, OptionInstance<T> option, T explicitDefault) {
        var access = (VideoOptionAccess<T>)(Object)option;
        List<T> choices;
        RowKind kind;
        if (option.get() instanceof Boolean) {
            choices = (List<T>)List.of(false, true);
            kind = RowKind.TOGGLE;
        } else if (option.values() instanceof OptionInstance.Enum<T> e) {
            choices = e.values();
            kind = RowKind.STEPPER;
        } else if (option.values() instanceof OptionInstance.SliderableEnum<T> e) {
            choices = e.values();
            kind = RowKind.STEPPER;
        } else if (option.values() instanceof OptionInstance.IntRangeBase range) {
            if ((long)range.maxInclusive()-range.minInclusive() > 4096) throw new IllegalStateException("Unresolved video range: " + id);
            choices = (List<T>)IntStream.rangeClosed(range.minInclusive(), range.maxInclusive()).boxed().toList();
            kind = RowKind.SLIDER;
        } else if (option.values() instanceof OptionInstance.SliderableValueSet<T> range) {
            // Use vanilla's non-linear mapping (e.g. FOV effects), not a second set of range rules.
            choices = IntStream.rangeClosed(0, 100).mapToObj(i -> range.fromSliderValue(i / 100.0)).distinct().toList();
            kind = RowKind.SLIDER;
        } else throw new IllegalStateException("Unsupported video option: " + id);
        var label = switch (id) {
            case "graphicsPreset" -> Component.translatable("mcvulkanrt.profile.vanilla");
            case "framerateLimit" -> Component.translatable("mcvulkanrt.setting.framerateLimit");
            default -> access.mcvulkanrt$caption();
        };
        session.add(new GraphicsOption<>(session, page, group, id, label, kind, 0, choices.size()-1,
                option::get, explicitDefault == null ? access::mcvulkanrt$initial : () -> explicitDefault,
                option::set, choices::get, value -> nearest(choices, value),
                value -> {
                    if (value == CloudStatus.FANCY) return Component.translatable("mcvulkanrt.clouds.fancy");
                    if (id.equals("framerateLimit")) return value.equals(Options.UNLIMITED_FRAMERATE_CUTOFF)
                            ? Component.translatable("options.framerateLimit.max") : Component.translatable("options.framerate", value);
                    return access.mcvulkanrt$format().apply(value);
                }, value -> {
            var tooltip = access.mcvulkanrt$tooltip().apply(value);
            return tooltip == null ? Component.translatableWithFallback("mcvulkanrt.tip." + id, "")
                    : ((VideoTooltipAccess)(Object)tooltip).mcvulkanrt$message();
        }, null, option));
    }

    private static <T> int nearest(List<T> values, T current) {
        int exact = values.indexOf(current);
        if (exact >= 0) return exact;
        int best = 0;
        if (current instanceof Number number) {
            double distance = Double.MAX_VALUE;
            for (int i=0; i<values.size(); i++) {
                double d = Math.abs(((Number)values.get(i)).doubleValue() - number.doubleValue());
                if (d < distance) { distance = d; best = i; }
            }
        }
        return best;
    }
}
