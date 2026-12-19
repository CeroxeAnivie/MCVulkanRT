package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FirstInstallTest {
    @TempDir Path root;

    @Test void existingVanillaPlayerGetsExactlyOneInitialization() throws IOException {
        var settings = root.resolve("config/mcvulkanrt-render.properties");
        var options = Files.writeString(root.resolve("options.txt"), "enableVsync:true\nmaxFps:80\n");
        assertTrue(FirstInstall.claim(settings, options));
        assertFalse(FirstInstall.claim(settings, options));
        assertTrue(Files.exists(settings));
    }

    @Test void newInstanceWithoutOptionsGetsDefaultsOnce() throws IOException {
        var settings = root.resolve("settings");
        var options = root.resolve("options.txt");
        assertTrue(FirstInstall.claim(settings, options));
        assertFalse(FirstInstall.claim(settings, options));
    }

    @Test void oldKeyMappingWithoutModConfigStillMeansUpgrade() throws IOException {
        var settings = root.resolve("settings");
        var options = Files.writeString(root.resolve("options.txt"), "key_key.mcvulkanrt.hud:key.keyboard.unknown\n");
        assertFalse(FirstInstall.claim(settings, options));
    }

    @Test void existingModConfigIsUntouchedEvenIfOptionsWereRecreated() throws IOException {
        var settings = Files.writeString(root.resolve("settings"), "rt=0\n");
        assertFalse(FirstInstall.claim(settings, root.resolve("options.txt")));
        assertEquals("rt=0\n", Files.readString(settings));
    }
}
