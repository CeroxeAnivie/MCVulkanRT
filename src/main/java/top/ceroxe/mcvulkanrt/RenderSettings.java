package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    FRAME_GENERATION("frameGeneration", "frameGeneration", true),
    STATUS_HUD("statusHud", "hideHud"),
    ITEM_LIGHTS("itemLights", "disableItemLights"),
    PARTICLE_LIGHTS("particleLights", "disableParticleLights"),
    BEACON_LIGHTS("beaconLights", "disableBeaconLights"),
    PIXEL_TRANSMISSION("pixelAlignedTransmission", "pixelAlignedTransmission", 0, 1, 0, true),
    SUN_RADIUS("sunRadius", "sunRadius", 0, 200, 100),
    CLOUD_SPEED("cloudSpeed", "cloudSpeed", 0, 200, 100),
    CLOUD_OPACITY("cloudOpacity", "cloudOpacity", 0, 100, 100),
    WIND_SPEED("windSpeed", "windSpeed", 0, 200, 100),
    ORE_INTENSITY("oreIntensity", "oreIntensity", 0, 200, 100),
    WETNESS("wetness", "wetness", 0, 100, 100),
    BLOOM("bloom", "bloom", 0, 200, 100),
    LENS_BLUR("lensBlur", "lensBlur", 0, 200, 100),
    LENS_FALLOFF("lensFalloff", "lensFalloff", 0, 200, 100),
    LENS_FRINGE("lensFringe", "lensFringe", 0, 200, 100),
    ADAPTATION("adaptation", "adaptation", 10, 300, 100),
    VANILLA_WATER("vanillaWater", "vanillaWater", 0, 1, 0, true),
    COMPACT_LIGHTING("compactLightingGain", "compactLightingGain", 0, 1, 0, true);

    private static volatile Map<RenderSettings, Integer> overrides = Map.of();
    private static volatile Map<RenderSettings, Integer> preview = Map.of();
    private static volatile Map<RenderSettings, Integer> startup = Map.of();
    private static volatile long revision;
    private static Path file;
    private static String language;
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
    public float factor() { return value() / 100f; }
    public static long revision() { return revision; }

    public int value() {
        Integer staged = preview.get(this);
        return staged != null ? staged : savedValue();
    }

    int savedValue() {
        Integer override = overrides.get(this);
        if (override != null) return override;
        return fallback();
    }

    /** One transient layer; never serialized, even if a command or language switch saves concurrently. */
    static synchronized void preview(Map<RenderSettings, Integer> values) {
        if (preview.equals(values)) return;
        values.forEach((setting, value) -> {
            if (setting.restartOnly() || value < setting.min || value > setting.max) throw new IllegalArgumentException(setting.key);
        });
        preview = Map.copyOf(values);
        revision++;
    }

    Integer override() { return overrides.get(this); }
    boolean restartOnly() { return this == VANILLA_WATER || this == COMPACT_LIGHTING; }
    public boolean startedEnabled() {
        Integer initial = startup.get(this);
        return initial == null ? enabled() : initial != 0;
    }
    boolean needsRestart() { return restartOnly() && startedEnabled() != enabled(); }

    int fallback() {
        if (isToggle()) {
            if (propertyEnables) return Boolean.parseBoolean(System.getProperty(property, Boolean.toString(defaultValue != 0))) ? 1 : 0;
            return Boolean.getBoolean(property) ? 0 : defaultValue;
        }
        return Math.clamp(Integer.getInteger(property, defaultValue), min, max);
    }

    static synchronized void load(Path path) {
        file = path;
        preview = Map.of();
        language = null;
        var loaded = new EnumMap<RenderSettings, Integer>(RenderSettings.class);
        if (Files.exists(path)) {
            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                var properties = new Properties();
                properties.load(reader);
                language = properties.getProperty("uiLanguage");
                for (var setting : values()) {
                    String raw = properties.getProperty(setting.key);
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
        startup = Map.of(VANILLA_WATER, VANILLA_WATER.value(), COMPACT_LIGHTING, COMPACT_LIGHTING.value());
    }

    void save(Integer value) throws IOException {
        saveAll(java.util.Collections.singletonMap(this, value));
    }

    /** A null entry removes just that override; untouched keys retain their current live value. */
    static synchronized void saveAll(Map<RenderSettings, Integer> changes) throws IOException {
        var next = new EnumMap<RenderSettings, Integer>(RenderSettings.class);
        next.putAll(overrides);
        changes.forEach((setting, value) -> {
            if (value == null) next.remove(setting);
            else {
                if (value < setting.min || value > setting.max) throw new IllegalArgumentException(setting.key);
                next.put(setting, value);
            }
        });
        if (next.equals(overrides)) return;
        persist(changes, null);
        overrides = Map.copyOf(next);
        revision++;
    }

    static synchronized String language(String gameLanguage) {
        if ("zh_cn".equals(language) || "en_us".equals(language)) return language;
        return gameLanguage.startsWith("zh_") ? "zh_cn" : "en_us";
    }

    static synchronized void saveLanguage(String code) throws IOException {
        if (!"en_us".equals(code) && !"zh_cn".equals(code)) throw new IllegalArgumentException("Unsupported menu language");
        persist(Map.of(), code);
        language = code;
    }

    private static void persist(Map<RenderSettings, Integer> changes, String menuLanguage) throws IOException {
        var properties = new Properties();
        // Keep keys from newer versions and never silently replace a damaged or unreadable file.
        if (Files.exists(file)) {
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid render settings file", invalid);
            }
        }
        if (menuLanguage != null) properties.setProperty("uiLanguage", menuLanguage);
        changes.forEach((setting, selected) -> {
            if (selected == null) properties.remove(setting.key);
            else properties.setProperty(setting.key, Integer.toString(selected));
        });
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "mcvulkanrt-render-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "MCVulkanRT render settings");
            }
            for (int attempt = 0; ; attempt++) {
                try {
                    Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
                    break;
                } catch (java.nio.file.AccessDeniedException busy) {
                    // A short-lived Windows file handle can forbid replacement of the old configuration.
                    if (attempt == 3 || Thread.currentThread().isInterrupted()) throw busy;
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L << attempt);
                }
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
