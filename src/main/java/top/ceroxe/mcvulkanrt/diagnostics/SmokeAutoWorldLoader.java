package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smoke-only world bootstrapper. The harness needs real chunk rendering and
 * Minecraft's own screenshot path, but UI automation by mouse coordinates is
 * too fragile for a regression gate. This class asks Minecraft's normal world
 * creation flow to create a disposable world when the client reaches the title
 * screen, then the harness removes that disposable save after the launched
 * process exits.
 */
public final class SmokeAutoWorldLoader {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.smokeAutoWorld.enabled";
    public static final String WORLD_ID_PROPERTY = "mcvulkanrt.smokeAutoWorld.worldId";
    public static final String WORLD_NAME_PROPERTY = "mcvulkanrt.smokeAutoWorld.worldName";
    public static final String WORLD_SEED_PROPERTY = "mcvulkanrt.smokeAutoWorld.seed";

    static final String WORLD_ID_PREFIX = "mcvulkanrt-smoke-";

    private static final String DEFAULT_WORLD_ID = WORLD_ID_PREFIX + "world";
    private static final String DEFAULT_WORLD_NAME = "MCVulkanRT Smoke World";
    private static final long DEFAULT_WORLD_SEED = 1L;
    private static final int MAX_WORLD_NAME_LENGTH = 64;

    private static final AtomicBoolean requested = new AtomicBoolean();
    private static final AtomicBoolean failureLogged = new AtomicBoolean();

    private SmokeAutoWorldLoader() {
    }

    public static void afterRenderFrame(Minecraft minecraft) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || requested.get()) {
            return;
        }
        if (!readyForAutomatedWorldCreation(minecraft)) {
            return;
        }

        Screen fallbackScreen = minecraft.gui.screen();
        if (!(fallbackScreen instanceof TitleScreen)) {
            return;
        }
        if (!requested.compareAndSet(false, true)) {
            return;
        }

        String worldId = configuredWorldId();
        String worldName = configuredWorldName();
        long seed = configuredWorldSeed();
        MCVulkanRT.LOGGER.info(
                "mcvulkanrt smoke auto world creating: id={}, name={}, seed={}",
                worldId,
                worldName,
                seed
        );
        try {
            minecraft.createWorldOpenFlows().createFreshLevel(
                    worldId,
                    new LevelSettings(
                            worldName,
                            GameType.CREATIVE,
                            new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                            true,
                            WorldDataConfiguration.DEFAULT
                    ),
                    new WorldOptions(seed, true, false),
                    WorldPresets::createNormalWorldDimensions,
                    fallbackScreen
            );
        } catch (RuntimeException | LinkageError ex) {
            if (failureLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.warn(
                        "mcvulkanrt smoke auto world creation failed: id={}, name={}",
                        worldId,
                        worldName,
                        ex
                );
            }
        }
    }

    static String configuredWorldId() {
        String configured = System.getProperty(WORLD_ID_PROPERTY, DEFAULT_WORLD_ID);
        return sanitizeDisposableWorldId(configured);
    }

    static String configuredWorldName() {
        String configured = System.getProperty(WORLD_NAME_PROPERTY, DEFAULT_WORLD_NAME);
        String trimmed = configured == null ? "" : configured.trim();
        if (trimmed.isEmpty()) {
            return DEFAULT_WORLD_NAME;
        }
        String normalized = trimmed
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace('\t', ' ')
                .trim();
        if (normalized.isEmpty()) {
            return DEFAULT_WORLD_NAME;
        }
        return normalized.length() <= MAX_WORLD_NAME_LENGTH
                ? normalized
                : normalized.substring(0, MAX_WORLD_NAME_LENGTH);
    }

    static long configuredWorldSeed() {
        String configured = System.getProperty(WORLD_SEED_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return DEFAULT_WORLD_SEED;
        }
        try {
            return Long.parseLong(configured.trim());
        } catch (NumberFormatException ignored) {
            return DEFAULT_WORLD_SEED;
        }
    }

    private static boolean readyForAutomatedWorldCreation(Minecraft minecraft) {
        return minecraft != null
                && minecraft.isGameLoadFinished()
                && minecraft.level == null
                && minecraft.player == null
                && minecraft.gui != null;
    }

    private static String sanitizeDisposableWorldId(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            trimmed = DEFAULT_WORLD_ID;
        }

        StringBuilder sanitized = new StringBuilder(trimmed.length());
        for (int index = 0; index < trimmed.length(); index++) {
            char character = trimmed.charAt(index);
            if (isSafeWorldIdCharacter(character)) {
                sanitized.append(character);
            } else {
                sanitized.append('_');
            }
        }

        String result = sanitized.toString();
        while (result.startsWith(".") || result.startsWith("_")) {
            result = result.substring(1);
        }
        if (result.isBlank()) {
            result = DEFAULT_WORLD_ID;
        }
        if (!result.toLowerCase(Locale.ROOT).startsWith(WORLD_ID_PREFIX)) {
            result = WORLD_ID_PREFIX + result;
        }
        return result;
    }

    private static boolean isSafeWorldIdCharacter(char character) {
        return (character >= 'a' && character <= 'z')
                || (character >= 'A' && character <= 'Z')
                || (character >= '0' && character <= '9')
                || character == '-'
                || character == '_'
                || character == '.';
    }
}
