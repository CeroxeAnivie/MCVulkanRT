package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Explicit reload-time dump of the resolved block atlas needed by the external G1 replay. */
public final class RtVanillaBlockAtlasCapture {
    public static final String DIRECTORY_PROPERTY = "mcvulkanrt.captureFirst.blockAtlasDir";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final Path DIRECTORY = resolveDirectory();
    private static final AtomicBoolean DUMPED = new AtomicBoolean();

    private RtVanillaBlockAtlasCapture() {
    }

    public static boolean enabled() {
        return DIRECTORY != null && !DUMPED.get();
    }

    public static void dumpIfConfigured(TextureAtlas atlas) {
        if (atlas == null || !enabled() || !TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())
                || !DUMPED.compareAndSet(false, true)) return;
        try {
            Files.createDirectories(DIRECTORY);
            atlas.dumpContents(TextureAtlas.LOCATION_BLOCKS, DIRECTORY);
            LOGGER.info("MCVulkanRT block atlas dump written: directory={}", DIRECTORY);
        } catch (IOException | RuntimeException failure) {
            DUMPED.set(false);
            LOGGER.error("MCVulkanRT block atlas dump failed: directory={}, reason={}", DIRECTORY,
                    detail(failure));
        }
    }

    private static Path resolveDirectory() {
        String configured = System.getProperty(DIRECTORY_PROPERTY);
        if (configured == null || configured.isBlank()) return null;
        try {
            Path path = Path.of(configured).toAbsolutePath().normalize();
            return path.isAbsolute() && path.getFileName() != null ? path : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }
}
