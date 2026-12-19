package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RenderSettingsTest {
    @TempDir Path directory;

    @Test void batchCommitsOnceAndResetsToStartupNotFactoryValue() throws IOException {
        var file = directory.resolve("batch.properties");
        RenderSettings.load(file);
        var changes = new java.util.EnumMap<RenderSettings, Integer>(RenderSettings.class);
        String previous = System.setProperty("mcvulkanrt.windSpeed", "76");
        try {
            long start = RenderSettings.revision();
            changes.put(RenderSettings.WIND_SPEED, 0);
            changes.put(RenderSettings.BLOOM, 165);
            RenderSettings.saveAll(changes);
            assertEquals(start + 1, RenderSettings.revision());
            RenderSettings.load(file);
            assertEquals(0, RenderSettings.WIND_SPEED.value());
            assertEquals(165, RenderSettings.BLOOM.value());
            changes.put(RenderSettings.WIND_SPEED, null);
            changes.put(RenderSettings.BLOOM, -1);
            assertThrows(IllegalArgumentException.class, () -> RenderSettings.saveAll(changes));
            assertEquals(0, RenderSettings.WIND_SPEED.value());
            assertEquals(start + 1, RenderSettings.revision());
            changes.remove(RenderSettings.BLOOM);
            RenderSettings.saveAll(changes);
            RenderSettings.load(file);
            assertNull(RenderSettings.WIND_SPEED.override());
            assertEquals(76, RenderSettings.WIND_SPEED.value());
            assertEquals(165, RenderSettings.BLOOM.value());
        } finally {
            if (previous == null) System.clearProperty("mcvulkanrt.windSpeed");
            else System.setProperty("mcvulkanrt.windSpeed", previous);
        }
    }

    @AfterEach void clearOverrides() {
        RenderSettings.load(directory.resolve("fresh.properties"));
    }

    @Test void previewNeverLeaksIntoLanguageOrOtherSaves() throws IOException {
        Path file = directory.resolve("preview.properties");
        RenderSettings.load(file);
        RenderSettings.BLOOM.save(63);
        long revision = RenderSettings.revision();
        var values = java.util.Map.of(RenderSettings.BLOOM, 24, RenderSettings.PHOTO_COLOR, 6);
        RenderSettings.preview(values);
        RenderSettings.preview(values);
        assertEquals(revision+1, RenderSettings.revision());
        assertEquals(24, RenderSettings.BLOOM.value());
        assertEquals(63, RenderSettings.BLOOM.savedValue());
        assertThrows(IllegalArgumentException.class, () -> RenderSettings.preview(java.util.Map.of(RenderSettings.VANILLA_WATER,1)));
        RenderSettings.saveLanguage("en_us");
        RenderSettings.WIND_SPEED.save(58);
        RenderSettings.preview(java.util.Map.of());
        assertEquals(63, RenderSettings.BLOOM.value());
        RenderSettings.load(file);
        assertEquals(63, RenderSettings.BLOOM.value());
        assertNull(RenderSettings.PHOTO_COLOR.override());
        assertEquals(58, RenderSettings.WIND_SPEED.value());
    }

    @Test void unrelatedSettingsAndDamagedFilesAreNotOverwritten() throws IOException {
        Path path = directory.resolve("mixed.properties");
        Files.writeString(path, "future=42\nrt=1\n");
        RenderSettings.load(path);
        RenderSettings.WIND_SPEED.save(0);
        assertTrue(Files.readString(path).contains("future=42"));
        String damaged = "future=\\uXXXX\n";
        Files.writeString(path, damaged);
        assertThrows(IOException.class, () -> RenderSettings.WIND_SPEED.save(90));
        assertEquals(damaged, Files.readString(path));
        assertEquals(0, RenderSettings.WIND_SPEED.value());
    }

    @Test void menuLocalePersistsIndependentlyOfTheRendererRevision() throws IOException {
        var file = directory.resolve("ui.properties");
        RenderSettings.load(file);
        assertEquals("zh_cn", RenderSettings.language("zh_cn"));
        assertEquals("en_us", RenderSettings.language("fr_fr"));
        long initial = RenderSettings.revision();
        RenderSettings.saveLanguage("en_us");
        assertEquals(initial, RenderSettings.revision());
        RenderSettings.BLOOM.save(95);
        RenderSettings.load(file);
        assertEquals("en_us", RenderSettings.language("zh_cn"));
        assertEquals(95, RenderSettings.BLOOM.value());
        assertThrows(IllegalArgumentException.class, () -> RenderSettings.saveLanguage("invalid"));
    }

    @Test void savesReloadsAndResetsOverrides() throws IOException {
        Path file = directory.resolve("render.properties");
        RenderSettings.load(file);
        assertTrue(RenderSettings.SHADOW_MOTION.enabled());
        assertEquals(3, RenderSettings.SHADOW_SCALE.value());

        RenderSettings.SHADOW_MOTION.save(0);
        RenderSettings.SHADOW_SCALE.save(5);
        assertFalse(RenderSettings.SHADOW_MOTION.enabled());
        assertEquals(5, RenderSettings.SHADOW_SCALE.value());
        assertThrows(IllegalArgumentException.class, () -> RenderSettings.SHADOW_SCALE.save(6));

        RenderSettings.load(file);
        assertFalse(RenderSettings.SHADOW_MOTION.enabled());
        assertEquals(5, RenderSettings.SHADOW_SCALE.value());
        RenderSettings.SHADOW_MOTION.save(null);
        RenderSettings.SHADOW_SCALE.save(null);
        RenderSettings.load(file);
        assertTrue(RenderSettings.SHADOW_MOTION.enabled());
        assertEquals(3, RenderSettings.SHADOW_SCALE.value());
    }

    @Test void atmosphereDefaultsOnAndItsOverrideSurvivesRestart() throws IOException {
        Path file=directory.resolve("atmosphere.properties");
        RenderSettings.load(file);
        assertTrue(RenderSettings.CINEMATIC_ATMOSPHERE.enabled());
        RenderSettings.CINEMATIC_ATMOSPHERE.save(0);
        RenderSettings.load(file); assertFalse(RenderSettings.CINEMATIC_ATMOSPHERE.enabled());
        RenderSettings.CINEMATIC_ATMOSPHERE.save(null);
        RenderSettings.load(file); assertTrue(RenderSettings.CINEMATIC_ATMOSPHERE.enabled());
    }

    @Test void freshInstallUsesCinemaColorWithoutCameraSampling() throws IOException {
        Path file=directory.resolve("camera.properties");
        RenderSettings.load(file);
        assertEquals(RenderSettings.PRINT_COLOR, RenderSettings.PHOTO_COLOR.value());
        for (var tool : new RenderSettings[]{RenderSettings.PHOTO_EXPOSURE, RenderSettings.PHOTO_LENS,
                RenderSettings.PHOTO_TRAILS, RenderSettings.PHOTO_DETAIL, RenderSettings.PHOTO_RECORDING}) assertFalse(tool.enabled());
        RenderSettings.PHOTO_COLOR.save(0);
        RenderSettings.load(file);
        assertEquals(0, RenderSettings.PHOTO_COLOR.value());
        RenderSettings.PHOTO_COLOR.save(null);
        assertEquals(RenderSettings.PRINT_COLOR, RenderSettings.PHOTO_COLOR.value());
    }

    @Test void failedWriteKeepsTheActiveSetting() throws IOException {
        Path blockedParent = Files.createFile(directory.resolve("file-not-a-directory"));
        RenderSettings.load(blockedParent.resolve("render.properties"));
        assertThrows(IOException.class, () -> RenderSettings.SHADOW_MOTION.save(0));
        assertTrue(RenderSettings.SHADOW_MOTION.enabled());
    }

    @Test void restartOnlyValuesAreLatchedBeforeTheFirstWorldLoads() throws IOException {
        var file = directory.resolve("boot.properties");
        RenderSettings.load(file);
        var water = RenderSettings.VANILLA_WATER;
        boolean old = water.startedEnabled();
        water.save(old ? 0 : 1);
        assertEquals(old, water.startedEnabled());
        assertTrue(water.needsRestart());
        RenderSettings.load(file);
        assertEquals(!old, water.startedEnabled());
        assertFalse(water.needsRestart());
    }

    @Test void settingRevisionChangesOnlyAfterPersistedOverridesChange() throws IOException {
        RenderSettings.load(directory.resolve("revision.properties"));
        long initialRevision = RenderSettings.revision();
        int selectedScale = RenderSettings.SHADOW_SCALE.value() == RenderSettings.SHADOW_SCALE.max()
                ? RenderSettings.SHADOW_SCALE.min() : RenderSettings.SHADOW_SCALE.value() + 1;

        RenderSettings.SHADOW_SCALE.save(selectedScale);
        assertEquals(initialRevision + 1, RenderSettings.revision());
        RenderSettings.SHADOW_SCALE.save(selectedScale);
        assertEquals(initialRevision + 1, RenderSettings.revision());
        RenderSettings.SHADOW_SCALE.save(null);
        assertEquals(initialRevision + 2, RenderSettings.revision());
    }
}
