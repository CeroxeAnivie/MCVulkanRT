package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;

/** Crash-safe filesystem publication for compact MCBR timeline indexes. */
public final class RendererBridgeTimelineFiles {
    private RendererBridgeTimelineFiles() {
    }

    public static void writeAtomically(RendererBridgeTimeline timeline, Path target) throws IOException {
        Objects.requireNonNull(timeline, "timeline");
        Path destination = absoluteTarget(target);
        Path parent = destination.getParent();
        Path temporary = parent.resolve(destination.getFileName() + ".tmp-" + UUID.randomUUID());
        boolean published = false;
        try {
            try (FileChannel channel = FileChannel.open(
                    temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                OutputStream output = Channels.newOutputStream(channel);
                RendererBridgeTimelineCodec.write(timeline, output);
                output.flush();
                channel.force(true);
            }
            // A non-atomic fallback could expose a partial or absent evidence index. Refuse to
            // publish instead and leave the previous complete index untouched.
            Files.move(
                    temporary,
                    destination,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
            );
            published = true;
        } finally {
            if (!published) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    public static RendererBridgeTimeline read(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        Path file = source.toAbsolutePath().normalize();
        if (!source.isAbsolute() || !Files.isRegularFile(file)) {
            throw new IOException("renderer bridge timeline must be an existing absolute file: " + source);
        }
        try (InputStream input = Files.newInputStream(file)) {
            return RendererBridgeTimelineCodec.read(input);
        }
    }

    private static Path absoluteTarget(Path target) throws IOException {
        Objects.requireNonNull(target, "target");
        Path destination = target.toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (!target.isAbsolute() || parent == null || !Files.isDirectory(parent)) {
            throw new IOException("renderer bridge timeline target must have an existing absolute parent: " + target);
        }
        return destination;
    }
}
