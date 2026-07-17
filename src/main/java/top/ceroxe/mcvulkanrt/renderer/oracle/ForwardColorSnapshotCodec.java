package top.ceroxe.mcvulkanrt.renderer.oracle;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/** Versioned binary transport for cross-JVM final-color artifacts. */
public final class ForwardColorSnapshotCodec {
    private static final int MAGIC = 0x4D434643; // MCFC
    private static final int VERSION = 1;

    private ForwardColorSnapshotCodec() {
    }

    public static void write(ForwardColorSnapshot snapshot, OutputStream output) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot");
        DataOutputStream data = new DataOutputStream(Objects.requireNonNull(output, "output"));
        data.writeInt(MAGIC);
        data.writeInt(VERSION);
        data.writeLong(snapshot.frameSequence());
        data.writeInt(snapshot.width());
        data.writeInt(snapshot.height());
        for (int pixel : snapshot.rgba8()) {
            data.writeInt(pixel);
        }
        data.flush();
    }

    public static ForwardColorSnapshot read(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(Objects.requireNonNull(input, "input"));
        if (data.readInt() != MAGIC) {
            throw new IOException("not an MCVulkanRT forward color artifact");
        }
        if (data.readInt() != VERSION) {
            throw new IOException("unsupported forward color artifact version");
        }
        long sequence = data.readLong();
        int width = data.readInt();
        int height = data.readInt();
        final int count;
        try {
            count = ForwardColorSnapshot.pixelCount(width, height);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid forward color extent", invalid);
        }
        int[] pixels = new int[count];
        for (int pixel = 0; pixel < count; pixel++) {
            pixels[pixel] = data.readInt();
        }
        return new ForwardColorSnapshot(sequence, width, height, pixels);
    }
}
