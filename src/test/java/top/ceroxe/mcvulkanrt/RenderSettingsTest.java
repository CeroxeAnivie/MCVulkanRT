package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

import static org.junit.jupiter.api.Assertions.*;

class RenderSettingsTest {
    @TempDir Path directory;

    @AfterEach void clearOverrides() {
        RenderSettings.load(directory.resolve("fresh.properties"));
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

    @Test void migratesLegacyChunkDeferralAndPersistsSoon() throws IOException {
        Path file = Files.writeString(directory.resolve("render.properties"), "deferChunkUpdates=1\n");
        RenderSettings.load(file);
        assertEquals(ChunkUpdateLatency.DEFERRED, RenderSettings.chunkUpdateLatency());
        RenderSettings.CHUNK_UPDATE_LATENCY.save(ChunkUpdateLatency.SOON.id());
        RenderSettings.load(file);
        assertEquals(ChunkUpdateLatency.SOON, RenderSettings.chunkUpdateLatency());
        assertFalse(Files.readString(file).contains("deferChunkUpdates"));
    }
}
