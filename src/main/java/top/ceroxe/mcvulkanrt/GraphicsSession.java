package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Files;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.bridge.ShadowPresenter;
import top.ceroxe.mcvulkanrt.ui.visual.SettingRow;
import static top.ceroxe.mcvulkanrt.RenderSettings.*;

/** Owns one configuration transaction, shared by all tabs, search results and rebuilds. */
final class GraphicsSession {
    private final Minecraft client;
    private final com.mojang.blaze3d.platform.Monitor monitor;
    private final Map<String, GraphicsOption<?>> rows = new LinkedHashMap<>();

    private final Runnable onEdit;
    private final QualityProfile profile;
    private final String frameRestriction;
    private boolean previewDirty = true, comparing, wasDragging, inWorld;
    private Map<RenderSettings,Integer> stagedPreview = Map.of();
    GraphicsLanguage language;

    GraphicsSession(Minecraft client, GraphicsLanguage language, Runnable onEdit) {
        this.client = client;
        this.language = language;
        this.onEdit = onEdit;
        monitor = client.getWindow().findBestMonitor();
        new GraphicsCatalog(this, client);
        profile = new QualityProfile(this);
        frameRestriction = GraphicsFeedback.frameRestriction(com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().name());
    }

    void add(GraphicsOption<?> row) {
        if (rows.putIfAbsent(row.id(), row) != null) throw new IllegalArgumentException(row.id());
    }

    GraphicsOption<?> require(String id) {
        var result = rows.get(id);
        if (result == null) throw new IllegalArgumentException("Missing graphics option: " + id);
        return result;
    }

    List<SettingRow> rows() { return List.copyOf(rows.values()); }
    List<SettingRow> menuRows() {
        var result = new java.util.ArrayList<SettingRow>(rows.values());
        result.add(profile);
        return result;
    }
    boolean changed() { return rows.values().stream().anyMatch(GraphicsOption::changed); }
    void undo() { stopPreview(); rows.values().forEach(GraphicsOption::reload); profile.clear(); invalidate(); }
    private void invalidate() { previewDirty = true; onEdit.run(); }
    void resetPage(String category, List<SettingRow> visibleRows) {
        // A preset spans several tabs. Reset the individual controls, never another page's values.
        for (var row : visibleRows) if (row.category().equals(category) && !row.id().equals("graphicsPreset") && !row.id().equals("qualityProfile")) row.reset();
    }

    void resetAll() {
        // Vanilla's FANCY preset (16 chunks) differs from a fresh install's initial distance (12).
        rows.values().forEach(GraphicsOption::stageDefault);
        profile.refresh();
        invalidate();
    }

    void edited(GraphicsOption<?> row) {
        var preset = require("graphicsPreset");
        if (row == preset) {
            var values = PresetPreview.collect((GraphicsPreset)preset.selected(), client);
            for (var item : rows.values()) if (item.vanilla != null && values.containsKey(item.vanilla))
                item.stageVanilla(values.get(item.vanilla));
        } else if (isPresetMember(row)) {
            if (rows.values().stream().anyMatch(r -> isPresetMember(r) && r.changed())) preset.stageVanilla(GraphicsPreset.CUSTOM);
            else preset.reload();
        }
        profile.refresh();
        invalidate();
    }

    private static boolean previewable(GraphicsOption<?> row) {
        if (row.mod == null) return false;
        return switch (row.mod) {
            case PHOTO_LENS, PHOTO_FOCUS, PHOTO_APERTURE, PHOTO_EXPOSURE, PHOTO_SHUTTER, PHOTO_ISO,
                    PHOTO_COMPENSATION, PHOTO_METERING, PHOTO_COLOR, PHOTO_DETAIL, PHOTO_RECORDING,
                    PHOTO_TRAILS, LENS_BLUR, LENS_FALLOFF, LENS_FRINGE, BLOOM, ADAPTATION, WETNESS,
                    WIND_SPEED, CLOUD_SPEED, CLOUD_OPACITY, ORE_INTENSITY, ORE_GLOW, RAIN_SURFACE_FILM,
                    SHADOW_SCALE, SHADOW_RECONSTRUCTION, SHADOW_MOTION, SUN_PENUMBRA, SUN_RADIUS,
                    DIRECTIONAL_SPECULAR, LOCAL_DIFFUSE_FILL, CINEMATIC_ATMOSPHERE -> true;
            default -> false;
        };
    }

    private static boolean defer(RenderSettings mod) {
        return mod == SHADOW_SCALE || mod == SUN_RADIUS || mod == LENS_BLUR || mod == PHOTO_APERTURE;
    }

    /** Publish at most once per rendered frame, not on every mouse event. */
    boolean preview(boolean dragging, boolean compare) {
        boolean world = client.level != null && RT.enabled() && value(RT) != 0 && RenderStatus.current().mode() != RenderStatus.Mode.FALLBACK;
        if (previewDirty || wasDragging != dragging || inWorld != world) {
            var next = new EnumMap<RenderSettings,Integer>(RenderSettings.class);
            if (world) for (var row : rows.values()) {
                if (!previewable(row) || !row.enabled()) continue;
                if (dragging && defer(row.mod)) {
                    if (stagedPreview.containsKey(row.mod)) next.put(row.mod, stagedPreview.get(row.mod));
                } else if (row.value() != row.mod.savedValue()) next.put(row.mod, row.value());
            }
            stagedPreview = next;
            inWorld = world;
            wasDragging = dragging;
            previewDirty = false;
            RenderSettings.preview(compare ? Map.of() : stagedPreview);
        } else if (comparing != compare) RenderSettings.preview(compare ? Map.of() : stagedPreview);
        comparing = compare;
        return !stagedPreview.isEmpty();
    }

    void stopPreview() {
        RenderSettings.preview(Map.of());
        stagedPreview = Map.of();
        comparing = false;
        previewDirty = true;
    }

    private boolean isPresetMember(GraphicsOption<?> row) {
        return switch (row.id()) {
            case "renderDistance", "simulationDistance", "entityDistanceScaling", "prioritizeChunkUpdates", "menuBackgroundBlurriness",
                    "biomeBlendRadius", "ambientOcclusion", "cloudStatus", "particles", "mipmapLevels", "entityShadows",
                    "cloudRange", "cutoutLeaves", "improvedTransparency", "weatherRadius", "maxAnisotropyBit", "textureFiltering" -> true;
            default -> false;
        };
    }

    private int value(RenderSettings s) { return require(s.key()).value(); }
    private Component needs(RenderSettings key) {
        return value(key) == 0 ? Component.translatable("mcvulkanrt.ui.requires", require(key.key()).label()) : null;
    }

    Component disabledReason(GraphicsOption<?> row) {
        if (row.mod == FRAME_GENERATION && row.value() == 0 && frameRestriction != null)
            return GraphicsFeedback.status(frameRestriction);
        if (row.mod == null) return switch (row.id()) {
            case "maxAnisotropyBit" -> require("textureFiltering").selected() == TextureFilteringMethod.ANISOTROPIC
                    ? null : Component.translatable("mcvulkanrt.ui.anisotropy");
            case "fullscreenResolution" -> row.max() == 0 ? Component.translatable("options.fullscreen.unavailable") : null;
            case "prioritizeChunkUpdates" -> value(CHUNK_UPDATE_LATENCY) == 0 ? null : Component.translatable("mcvulkanrt.ui.priority");
            default -> null;
        };
        switch (row.mod) {
            case RT, STATUS_HUD, CHUNK_BUILD_THREADS, CHUNK_UPDATE_LATENCY, ENTITY_OCCLUSION, ENTITY_TRANSLUCENT_SORTING,
                    TERRAIN_TRANSLUCENT_SORTING, FOG_OCCLUSION, BLOCK_FACE_CULLING, VISIBLE_TEXTURE_ANIMATIONS,
                    FRAME_GENERATION, VANILLA_WATER, COMPACT_LIGHTING -> { return null; }
        }
        if (value(RT) == 0) return needs(RT);
        if (value(CINEMATIC_ATMOSPHERE) == 0) switch (row.mod) {
            case CLOUD_OPACITY, CLOUD_SPEED, WIND_SPEED, LOCAL_DIFFUSE_FILL, RAIN_SURFACE_FILM, WETNESS, ORE_GLOW,
                    ORE_INTENSITY, BLOOM, PHOTO_LENS, PHOTO_FOCUS, LENS_BLUR, LENS_FALLOFF, LENS_FRINGE, PHOTO_EXPOSURE,
                    PHOTO_APERTURE, PHOTO_SHUTTER, PHOTO_ISO, PHOTO_COMPENSATION, PHOTO_METERING, ADAPTATION, PHOTO_TRAILS,
                    PHOTO_COLOR, PHOTO_DETAIL, PHOTO_RECORDING -> { return needs(CINEMATIC_ATMOSPHERE); }
        }
        int lens = value(PHOTO_LENS), mode = value(PHOTO_EXPOSURE);
        return switch (row.mod) {
            case DYNAMIC_LIGHTS -> needs(LOCAL_LIGHTS);
            case PARTICLE_LIGHTS, BEACON_LIGHTS, ITEM_LIGHTS -> value(LOCAL_LIGHTS) == 0 ? needs(LOCAL_LIGHTS) : needs(DYNAMIC_LIGHTS);
            case SUN_PENUMBRA -> needs(SHADOW_RECONSTRUCTION);
            case SHADOW_MOTION -> value(SHADOW_SCALE) == 1 ? Component.translatable("mcvulkanrt.ui.coarse") : needs(SHADOW_RECONSTRUCTION);
            case SUN_RADIUS -> value(SHADOW_RECONSTRUCTION) == 0 ? needs(SHADOW_RECONSTRUCTION) : needs(SUN_PENUMBRA);
            case OPTICAL_DIFFUSE, PIXEL_TRANSMISSION -> value(COMPACT_LIGHTING) != 0 || (!COMPACT_LIGHTING.startedEnabled() && !ShadowPresenter.SUPPORTS_OPTICAL_DIFFUSE)
                    ? Component.translatable("mcvulkanrt.ui.hdr") : row.mod == PIXEL_TRANSMISSION ? needs(OPTICAL_DIFFUSE) : null;
            case DIELECTRIC_REFINEMENT -> needs(DIELECTRIC_RADIANCE);
            case LIQUID_SURFACE -> needs(LIQUID_MEDIA);
            case ORE_INTENSITY -> needs(ORE_GLOW);
            case WETNESS -> needs(RAIN_SURFACE_FILM);
            case CLOUD_OPACITY, CLOUD_SPEED -> require("cloudStatus").selected() == CloudStatus.OFF ? Component.translatable("mcvulkanrt.ui.clouds") : null;
            case LENS_FRINGE -> lens == 1 || lens == 2 ? null : Component.translatable("mcvulkanrt.ui.wide");
            case LENS_FALLOFF -> needs(PHOTO_LENS);
            case PHOTO_FOCUS, LENS_BLUR -> lens == 3 || lens == 4 || lens == 6 || lens == 7 ? null : Component.translatable("mcvulkanrt.ui.focus");
            case PHOTO_ISO, PHOTO_COMPENSATION -> needs(PHOTO_EXPOSURE);
            case ADAPTATION, PHOTO_METERING -> mode >= 1 && mode <= 3 ? null : Component.translatable("mcvulkanrt.ui.auto");
            case PHOTO_SHUTTER -> mode == 3 || mode == 4 || (mode == 0 && value(PHOTO_TRAILS) == 1) ? null : Component.translatable("mcvulkanrt.ui.shutter");
            case PHOTO_APERTURE -> mode == 1 || mode == 3 ? Component.translatable("mcvulkanrt.ui.aperture") : null;
            default -> null;
        };
    }

    Component status(GraphicsOption<?> row) {
        if (row.mod == RT || row.mod == FRAME_GENERATION) {
            String state;
            if (row.mod == FRAME_GENERATION && frameRestriction != null) state = frameRestriction;
            else if (!row.mod.enabled()) state = "off";
            else if (client.level == null) state = "world";
            else if (row.mod == FRAME_GENERATION) state = top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe.state();
            else state = switch (RenderStatus.current().mode()) {
                case ACTIVE -> "active";
                case DISABLED -> "off";
                case WAITING -> "preparing";
                case FALLBACK -> "fallback";
            };
            return GraphicsFeedback.status(state);
        }
        if ((row.mod != null && row.mod.restartOnly()) || row.id().equals("preferredGraphicsBackend") || row.id().equals("exclusiveFullscreen"))
            return GraphicsFeedback.status("restart");
        if (previewable(row) && RT.enabled() && value(RT) != 0) {
            if (client.level == null) return GraphicsFeedback.status("world");
            if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) return GraphicsFeedback.status("fallback");
            return GraphicsFeedback.status(comparing ? "original" : defer(row.mod) ? "release" : "live");
        }
        return GraphicsFeedback.status("apply");
    }

    boolean displayChanged() { return require("fullscreen").changed() || require("fullscreenResolution").changed(); }
    boolean sameMonitor() { return client.getWindow().findBestMonitor() == monitor; }
    void revertDisplay() {
        require("fullscreen").reload();
        require("fullscreenResolution").reload();
        invalidate();
    }
    boolean needsWarning() {
        var opt = require("improvedTransparency");
        return opt.changed() && opt.value() == 1 && client.getGpuWarnlistManager().willShowWarning();
    }

    void apply() throws IOException {
        var changes = new EnumMap<RenderSettings, Integer>(RenderSettings.class);
        var o = client.options;
        var vanilla = rows.values().stream().filter(r -> r.mod == null && r.changed()).toList();
        if (!vanilla.isEmpty()) {
            if (require("fullscreenResolution").changed() && !java.util.Objects.equals(client.getWindow().findBestMonitor(), monitor))
                throw new IOException("Fullscreen monitor changed");
            var file = o.getFile().toPath();
            if (Files.exists(file) && (!Files.isRegularFile(file) || !Files.isWritable(file)))
                throw new IOException("Minecraft options are not writable");
            for (var option : vanilla) if (!option.valid()) throw new IOException("Invalid setting: " + option.id());
        }
        for (var row : rows.values()) if (row.mod != null && row.changed()) changes.put(row.mod, row.override());
        stopPreview();
        if (vanilla.isEmpty() && !changes.isEmpty()) RenderSettings.saveAll(changes);
        if (!vanilla.isEmpty()) {
            int mip = o.mipmapLevels().get(), anisotropy = o.maxAnisotropyBit().get();
            var texture = o.textureFiltering().get();
            var preset = require("graphicsPreset");
            var restorePreset = preset.restorePoint();
            var restore = vanilla.stream().filter(v -> v != preset).map(GraphicsOption::restorePoint).toList();
            try {
                for (var row : vanilla) if (row != preset && !row.id().equals("guiScale")) row.publish();
                if (preset.changed() || vanilla.stream().anyMatch(this::isPresetMember)) PresetPreview.captureWrites(preset::publish);
                if (require("fullscreenResolution").changed()) client.getWindow().changeFullscreenVideoMode();
                if (require("guiScale").changed()) require("guiScale").publish();
                GraphicsSave.commit(o, vanilla, changes);
            } catch (RuntimeException | IOException failure) {
                for (var action : restore.reversed()) try { action.run(); }
                catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
                try {
                    PresetPreview.captureWrites(restorePreset);
                    if (require("fullscreenResolution").changed()) client.getWindow().changeFullscreenVideoMode();
                    o.broadcastOptions();
                } catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
            if (mip != o.mipmapLevels().get() || anisotropy != o.maxAnisotropyBit().get() || texture != o.textureFiltering().get()) {
                client.updateMaxMipLevel(o.mipmapLevels().get());
                client.delayTextureReload();
            }
        }
        undo();
    }
}
