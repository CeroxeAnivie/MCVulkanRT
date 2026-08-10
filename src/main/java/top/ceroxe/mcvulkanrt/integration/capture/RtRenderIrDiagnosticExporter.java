package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.IOException;
import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Explicit, one-shot diagnostic export of a complete immutable Render IR frame.
 *
 * <p>The property is intentionally absent in production. When enabled, the render owner only
 * hands the already-frozen IR to one daemon writer; no Minecraft object or mutable buffer crosses
 * the diagnostic boundary. Encoding streams through one bounded transfer buffer, and atomic
 * replacement prevents a replay reader from observing a partial file.</p>
 */
public final class RtRenderIrDiagnosticExporter {
    public static final String PATH_PROPERTY = "mcvulkanrt.captureFirst.irDump";
    private static final int MAX_DUMP_BYTES = 512 * 1024 * 1024;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final Path TARGET = resolveTarget();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private RtRenderIrDiagnosticExporter() {
    }

    public static boolean enabled() {
        return TARGET != null && !STARTED.get();
    }

    public static void dumpIfConfigured(RtRenderIr ir) {
        if (ir == null || !enabled() || !STARTED.compareAndSet(false, true)) return;
        // The IR is immutable, so the writer can stream it without retaining Minecraft objects or
        // creating a frame-sized heap array on the render thread.
        Thread writer = new Thread(() -> encodeAndWrite(ir), "mcvulkanrt-capture-ir-dump");
        writer.setDaemon(true);
        writer.start();
    }

    private static void encodeAndWrite(RtRenderIr ir) {
        Path temporary = null;
        try {
            long expectedBytes = RtRenderIrCodec.encodedSize(ir);
            if (expectedBytes > MAX_DUMP_BYTES) {
                throw new IllegalArgumentException(
                        "IR export exceeded bound: bytes=" + expectedBytes);
            }
            Path parent = TARGET.getParent();
            if (parent != null) Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, TARGET.getFileName().toString(), ".tmp");
            long encodedBytes;
            try (OutputStream output = new BufferedOutputStream(
                    Files.newOutputStream(temporary), 64 * 1024)) {
                encodedBytes = RtRenderIrCodec.write(ir, output);
            }
            if (encodedBytes != expectedBytes || Files.size(temporary) != encodedBytes) {
                throw new IOException("IR export byte count diverged: expected=" + expectedBytes
                        + " encoded=" + encodedBytes + " file=" + Files.size(temporary));
            }
            try {
                Files.move(temporary, TARGET, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, TARGET, StandardCopyOption.REPLACE_EXISTING);
            }
            LOGGER.info(
                    "MCVulkanRT capture-first IR dump written: path={}, bytes={}, frame={}, sceneRevision={}, sections={}",
                    TARGET, encodedBytes, ir.frameSequence(), ir.sceneRevision(), ir.sections().size());
        } catch (IOException | RuntimeException failure) {
            STARTED.set(false);
            LOGGER.error("MCVulkanRT capture-first IR dump failed: path={}, reason={}", TARGET,
                    detail(failure));
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    LOGGER.warn("MCVulkanRT capture-first IR temporary cleanup failed: path={}",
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
