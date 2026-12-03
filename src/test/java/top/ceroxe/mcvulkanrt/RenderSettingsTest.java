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

    @Test void failedWriteKeepsTheActiveSetting() throws IOException {
        Path blockedParent = Files.createFile(directory.resolve("file-not-a-directory"));
        RenderSettings.load(blockedParent.resolve("render.properties"));
        assertThrows(IOException.class, () -> RenderSettings.SHADOW_MOTION.save(0));
        assertTrue(RenderSettings.SHADOW_MOTION.enabled());
    }
}
