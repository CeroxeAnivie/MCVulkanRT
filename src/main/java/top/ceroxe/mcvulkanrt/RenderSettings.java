package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** User overrides are published together after the config file is saved. */
public enum RenderSettings {
    RT("rt", "disabled"),
    CINEMATIC_ATMOSPHERE("cinematicAtmosphere", "disableCinematicAtmosphere"),
    LOCAL_DIFFUSE_FILL("localDiffuseFill", "disableLocalDiffuseFill"),
    RAIN_SURFACE_FILM("rainSurfaceFilm", "disableRainSurfaceFilm"),
    ORE_GLOW("oreGlow", "disableOreGlow"),
    PHOTO_LENS("photoLens", "photoLens", 0, 7, 0),
    PHOTO_FOCUS("photoFocus", "photoFocus", 0, 7, 0),
    PHOTO_APERTURE("photoAperture", "photoAperture", 0, 7, 4),
    PHOTO_EXPOSURE("photoExposure", "photoExposure", 0, 4, 0),
    PHOTO_SHUTTER("photoShutter", "photoShutter", 0, 10, 3),
    PHOTO_ISO("photoIso", "photoIso", 0, 6, 0),
    PHOTO_COMPENSATION("photoCompensation", "photoCompensation", 0, 12, 6),
    PHOTO_METERING("photoMetering", "photoMetering", 0, 2, 0),
    PHOTO_TRAILS("photoTrails", "photoTrails", 0, 1, 0, true),
    PHOTO_COLOR("photoColor", "photoColor", 0, RenderSettings.PRINT_COLOR, RenderSettings.PRINT_COLOR),
    PHOTO_DETAIL("photoDetail", "photoDetail", 0, 3, 0),
    PHOTO_RECORDING("photoRecording", "photoRecording", 0, 4, 0),
    CHUNK_BUILD_THREADS("chunkBuildThreads", "chunkBuildThreads", 0, 64, 0),
    CHUNK_UPDATE_LATENCY("chunkUpdateLatency", "chunkUpdateLatency", 0, 3, 0),
    ENTITY_OCCLUSION("entityOcclusion", "entityOcclusion", 0, 1, 0, true),
    ENTITY_TRANSLUCENT_SORTING("entityTranslucentSorting", "entityTranslucentSorting", 0, 1, 0, true),
    TERRAIN_TRANSLUCENT_SORTING("terrainTranslucentSorting", "terrainTranslucentSorting", 0, 1, 0, true),
    FOG_OCCLUSION("fogOcclusion", "fogOcclusion", 0, 1, 0, true),
    BLOCK_FACE_CULLING("blockFaceCulling", "blockFaceCulling", 0, 1, 0, true),
    VISIBLE_TEXTURE_ANIMATIONS("visibleTextureAnimations", "visibleTextureAnimations", 0, 1, 0, true),
    LOCAL_LIGHTS("localLights", "localLightsDisabled"),
    DYNAMIC_LIGHTS("dynamicLights", "dynamicLightsDisabled"),
    ENTITY_GEOMETRY("entityGeometry", "featureGeometryDisabled"),
    DIRECTIONAL_SPECULAR("directionalSpecular", "disableDirectionalSpecular"),
    SUN_PENUMBRA("sunPenumbra", "disableSunPenumbra"),
    SHADOW_RECONSTRUCTION("shadowReconstruction", "disableShadowReconstruction"),
    SHADOW_MOTION("shadowMotion", "disableShadowMotion"),
    SHADOW_SCALE("shadowScale", "shadowScale", 1, 5, 3),
    OPTICAL_DIFFUSE("opticalDiffuse", "disableOpticalDiffuse"),
    DIELECTRIC_RADIANCE("dielectricRadiance", "disableDielectricRadiance"),
    DIELECTRIC_REFINEMENT("dielectricRefinement", "disableDielectricRefinement"),
    LIQUID_MEDIA("liquidMedia", "disableLiquidMedia"),
    LIQUID_SURFACE("liquidSurface", "disableLiquidSurface"),
    FRAME_GENERATION("frameGeneration", "frameGeneration", true);

    private static volatile Map<RenderSettings, Integer> overrides = Map.of();
    private static long revision;
    private static Path file;
    public static final int PRINT_COLOR = 8;
    private final String key;
    private final String property;
    private final int min, max, defaultValue;
    private final boolean propertyEnables;

    RenderSettings(String key, String disableProperty) {
        this(key, disableProperty, false);
    }

    RenderSettings(String key, String property, int min, int max, int defaultValue) {
        this(key, property, min, max, defaultValue, false);
    }

    RenderSettings(String key, String property, boolean propertyEnables) {
        this(key, property, 0, 1, 1, propertyEnables);
    }

    RenderSettings(String key, String property, int min, int max, int defaultValue, boolean propertyEnables) {
        this.key = key;
        this.property = "mcvulkanrt." + property;
        this.min = min;
        this.max = max;
        this.defaultValue = defaultValue;
        this.propertyEnables = propertyEnables;
    }

    String key() { return key; }
    int min() { return min; }
    int max() { return max; }
    boolean isToggle() { return min == 0 && max == 1; }
    String display() {
        if (this == CHUNK_UPDATE_LATENCY) return chunkUpdateLatency().key();
        return isToggle() ? (enabled() ? "on" : "off") : Integer.toString(value());
    }

    public static ChunkUpdateLatency chunkUpdateLatency() {
        return ChunkUpdateLatency.fromId(CHUNK_UPDATE_LATENCY.value());
    }

    public boolean enabled() { return value() != 0; }
    public static long revision() { return revision; }

    public int value() {
        Integer override = overrides.get(this);
        if (override != null) return override;
        if (this == CHUNK_UPDATE_LATENCY && System.getProperty(property) == null
                && Boolean.getBoolean("mcvulkanrt.deferChunkUpdates")) return ChunkUpdateLatency.DEFERRED.id();
        if (isToggle()) {
            if (propertyEnables) return Boolean.parseBoolean(System.getProperty(property, Boolean.toString(defaultValue != 0))) ? 1 : 0;
            return Boolean.getBoolean(property) ? 0 : defaultValue;
        }
        return Math.clamp(Integer.getInteger(property, defaultValue), min, max);
    }

    static void load(Path path) {
        file = path;
        var loaded = new EnumMap<RenderSettings, Integer>(RenderSettings.class);
        if (Files.exists(path)) {
            try (var reader = Files.newBufferedReader(path)) {
                var properties = new Properties();
                properties.load(reader);
                for (var setting : values()) {
                    String raw = properties.getProperty(setting.key);
                    if (raw == null && setting == CHUNK_UPDATE_LATENCY) raw = properties.getProperty("deferChunkUpdates");
                    if (raw == null) continue;
                    try {
                        int value = Integer.parseInt(raw);
                        if (value < setting.min || value > setting.max) throw new NumberFormatException();
                        loaded.put(setting, value);
                    } catch (NumberFormatException invalid) {
                        MCVulkanRTClient.LOG.warn("Ignoring invalid render setting: key={}", setting.key);
                    }
                }
            } catch (IOException | IllegalArgumentException failure) {
                MCVulkanRTClient.LOG.warn("Could not read render settings: file={}", path, failure);
            }
        }
        overrides = Map.copyOf(loaded);
    }

    void save(Integer value) throws IOException {
        if (value != null && (value < min || value > max)) throw new IllegalArgumentException(key);
        var next = new EnumMap<RenderSettings, Integer>(RenderSettings.class);
        next.putAll(overrides);
        if (value == null) next.remove(this);
        else next.put(this, value);
        if (next.equals(overrides)) return;

        var properties = new Properties();
        next.forEach((setting, selected) -> properties.setProperty(setting.key, Integer.toString(selected)));
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "mcvulkanrt-render-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                properties.store(writer, "MCVulkanRT render settings");
            }
            for(int attempt=0;;attempt++) {
                try { Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING); break; }
                catch(java.nio.file.AccessDeniedException busy) {
                    // A short-lived Windows file handle can forbid replacement of the old configuration.
                    if(attempt==3 || Thread.currentThread().isInterrupted())throw busy;
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L << attempt);
                }
            }
            overrides = Map.copyOf(next);
            revision++;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
