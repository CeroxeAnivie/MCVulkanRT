package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Screenshot;
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot capture of the vanilla opaque/cutout world layer immediately before translucent terrain.
 *
 * <p>This is a diagnostic-only G0 boundary. The property is absent by default, and the callback
 * performs the file write on Minecraft's existing IO pool after the GPU readback has completed;
 * the render owner never waits on disk. Translucent terrain, sky, clouds, hand, GUI, and screen
 * effects therefore remain outside this stationary opaque/cutout image gate.</p>
 */
public final class RtVanillaWorldFrameCapture {
    public static final String PATH_PROPERTY = "mcvulkanrt.captureFirst.vanillaFrame";
    private static final long MAX_PIXELS = 16_777_216L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final Path TARGET = resolveTarget();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private RtVanillaWorldFrameCapture() {
    }

    public static boolean enabled() {
        return TARGET != null && !STARTED.get();
    }

    public static void captureIfConfigured(RenderTarget target, RtRenderIr imageIr) {
        // The PNG must describe the same complete stationary scene that the IR exporter sees.
        // Capturing the first render target would otherwise freeze a sky/leaf-only warmup frame
        // while chunk compilation is still populating opaque terrain.
        if (target == null || imageIr == null || !enabled()
                || !STARTED.compareAndSet(false, true)) return;
        long pixels = (long) target.width * target.height;
        if (target.width <= 0 || target.height <= 0 || pixels > MAX_PIXELS) {
            STARTED.set(false);
            LOGGER.error("MCVulkanRT vanilla world frame capture rejected dimensions: {}x{}",
                    target.width, target.height);
            return;
        }
        try {
            Screenshot.takeScreenshot(target, image -> Util.ioPool().execute(
                    () -> write(image, imageIr)));
        } catch (RuntimeException failure) {
            STARTED.set(false);
            LOGGER.error("MCVulkanRT vanilla world frame capture rejected: {}", detail(failure));
        }
    }

    private static void write(NativeImage image, RtRenderIr imageIr) {
        Path temporary = null;
        try (image) {
            Path parent = TARGET.getParent();
            if (parent != null) Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, TARGET.getFileName().toString(), ".tmp");
            image.writeToFile(temporary.toFile());
            try {
                Files.move(temporary, TARGET, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, TARGET, StandardCopyOption.REPLACE_EXISTING);
            }
            LOGGER.info(
                    "MCVulkanRT vanilla world frame written: path={}, pixels={}, frame={}, sceneRevision={}, sections={}, solid={}, cutout={}",
                    TARGET, image.getWidth() * image.getHeight(), imageIr.frameSequence(),
                    imageIr.sceneRevision(), imageIr.sections().size(), true, true);
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("MCVulkanRT vanilla world frame write failed: path={}, reason={}", TARGET,
                    detail(failure));
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    LOGGER.warn("MCVulkanRT vanilla world frame temporary cleanup failed: path={}",
                            temporary);
                }
            }
        }
    }

    private static Path resolveTarget() {
        String configured = System.getProperty(PATH_PROPERTY);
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
