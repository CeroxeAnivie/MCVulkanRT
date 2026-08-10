package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded, versioned transport for one immutable Render IR snapshot.
 *
 * <p>The codec is deliberately independent of Minecraft and of any renderer provider. It exists
 * so a real captured frame can be replayed in a separate process without retaining live game
 * objects. Raw bytes and their producer byte order are part of the contract.
 */
public final class RtRenderIrCodec {
    private static final int MAGIC = 0x4D43_5249; // MCRI
    private static final int VERSION = 1;
    private static final int MAX_FRAME_BYTES = 512 * 1024 * 1024;

    private RtRenderIrCodec() {
    }

    public static byte[] encode(RtRenderIr ir) {
        long encodedSize = encodedSize(ir);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) encodedSize);
            write(ir, bytes);
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("in-memory IR encoding failed", impossible);
        }
    }

    /** Writes one complete frame without materializing a frame-sized heap array. */
    public static long write(RtRenderIr ir, OutputStream destination) throws IOException {
        long encodedSize = encodedSize(ir);
        DataOutputStream out = new DataOutputStream(
                java.util.Objects.requireNonNull(destination, "destination"));
        byte[] transfer = new byte[64 * 1024];
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeLong(ir.frameSequence());
        out.writeLong(ir.sceneRevision());
        RtRenderIrCamera camera = ir.camera();
        for (float value : camera.viewProjection()) out.writeFloat(value);
        out.writeDouble(camera.x());
        out.writeDouble(camera.y());
        out.writeDouble(camera.z());
        out.writeInt(ir.sections().size());
        for (RtRenderIrSection section : ir.sections()) writeSection(out, section, transfer);
        out.flush();
        return encodedSize;
    }

    public static long encodedSize(RtRenderIr ir) {
        if (ir == null) throw new IllegalArgumentException("ir must not be null");
        try {
            // Fixed frame header plus fixed metadata, byte-order tag, and length for both buffers.
            long size = 116L;
            size = Math.addExact(size, Math.multiplyExact(170L, ir.sections().size()));
            size = Math.addExact(size, ir.totalBytes());
            if (size > MAX_FRAME_BYTES) {
                throw new IllegalArgumentException("encoded IR exceeds codec frame limit");
            }
            return size;
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("encoded IR size overflow", overflow);
        }
    }

    public static RtRenderIr decode(byte[] encoded) {
        if (encoded == null || encoded.length == 0 || encoded.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("encoded IR is missing or exceeds codec limit");
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded));
            if (in.readInt() != MAGIC) throw new IllegalArgumentException("unknown IR magic");
            if (in.readInt() != VERSION) throw new IllegalArgumentException("unsupported IR version");
            long frameSequence = readNonNegativeLong(in, "frameSequence");
            long sceneRevision = readNonNegativeLong(in, "sceneRevision");
            float[] viewProjection = new float[16];
            for (int i = 0; i < viewProjection.length; i++) viewProjection[i] = in.readFloat();
            RtRenderIrCamera camera = new RtRenderIrCamera(
                    viewProjection, in.readDouble(), in.readDouble(), in.readDouble());
            int sectionCount = in.readInt();
            if (sectionCount < 0 || sectionCount > RtRenderIr.MAX_SECTIONS) {
                throw new IllegalArgumentException("section count exceeds IR bound");
            }
            List<RtRenderIrSection> sections = new ArrayList<>(sectionCount);
            long totalBytes = 0L;
            for (int i = 0; i < sectionCount; i++) {
                RtRenderIrSection section = readSection(in);
                totalBytes = Math.addExact(totalBytes, section.totalBytes());
                if (totalBytes > MAX_FRAME_BYTES) {
                    throw new IllegalArgumentException("decoded IR exceeds codec frame limit");
                }
                sections.add(section);
            }
            if (in.read() != -1) throw new IllegalArgumentException("trailing IR bytes");
            return new RtRenderIr(frameSequence, sceneRevision, camera, sections);
        } catch (EOFException | ArithmeticException invalid) {
            throw new IllegalArgumentException("truncated or overflowing IR", invalid);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("invalid IR stream", invalid);
        }
    }

    private static void writeSection(
            DataOutputStream out,
            RtRenderIrSection section,
            byte[] transfer
    )
            throws IOException {
        out.writeLong(section.sectionKey());
        out.writeLong(section.geometryRevision());
        out.writeInt(section.layerId());
        out.writeLong(section.materialRevision());
        out.writeInt(section.vertexStride());
        out.writeInt(section.vertexCount());
        out.writeInt(section.indexElementBytes());
        out.writeInt(section.indexCount());
        RtVertexLayout layout = section.vertexLayout();
        out.writeInt(layout.stride());
        out.writeInt(layout.positionOffset());
        out.writeInt(layout.uvOffset());
        out.writeInt(layout.colorOffset());
        out.writeInt(layout.lightOffset());
        out.writeInt(layout.normalOffset());
        RtMaterialBinding material = section.material();
        out.writeLong(material.materialId());
        out.writeLong(material.textureId());
        out.writeInt(material.blendMode());
        out.writeFloat(material.alphaCutoff());
        out.writeInt(section.rasterSemantic().ordinal());
        for (float value : section.transform().matrix()) out.writeFloat(value);
        writeBuffer(out, section.vertexBytes(), transfer);
        writeBuffer(out, section.indexBytes(), transfer);
    }

    private static RtRenderIrSection readSection(DataInputStream in) throws IOException {
        long sectionKey = readNonZeroLong(in, "sectionKey");
        long geometryRevision = readNonNegativeLong(in, "geometryRevision");
        int layerId = in.readInt();
        long materialRevision = readNonNegativeLong(in, "materialRevision");
        int vertexStride = in.readInt();
        int vertexCount = in.readInt();
        int indexElementBytes = in.readInt();
        int indexCount = in.readInt();
        RtVertexLayout layout = new RtVertexLayout(
                in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
        RtMaterialBinding material = new RtMaterialBinding(
                in.readLong(), in.readLong(), in.readInt(), in.readFloat());
        int semanticOrdinal = in.readInt();
        RtRasterSemantic[] semantics = RtRasterSemantic.values();
        if (semanticOrdinal < 0 || semanticOrdinal >= semantics.length) {
            throw new IllegalArgumentException("unknown raster semantic");
        }
        float[] transform = new float[16];
        for (int i = 0; i < transform.length; i++) transform[i] = in.readFloat();
        ByteBuffer vertexBytes = readBuffer(in);
        ByteBuffer indexBytes = readBuffer(in);
        return new RtRenderIrSection(
                sectionKey, geometryRevision, layerId, materialRevision, vertexStride, vertexCount,
                indexElementBytes, indexCount, vertexBytes, indexBytes, layout, material,
                semantics[semanticOrdinal], new RtRenderIrTransform(transform));
    }

    private static void writeBuffer(
            DataOutputStream out,
            ByteBuffer source,
            byte[] transfer
    ) throws IOException {
        ByteBuffer bytes = source.asReadOnlyBuffer().order(source.order());
        out.writeByte(bytes.order() == ByteOrder.LITTLE_ENDIAN ? 1 : 0);
        int length = bytes.remaining();
        if (length > RtRenderIrSection.MAX_SECTION_BYTES) {
            throw new IllegalArgumentException("section buffer exceeds IR bound");
        }
        out.writeInt(length);
        while (bytes.hasRemaining()) {
            int count = Math.min(bytes.remaining(), transfer.length);
            bytes.get(transfer, 0, count);
            out.write(transfer, 0, count);
        }
    }

    private static ByteBuffer readBuffer(DataInputStream in) throws IOException {
        int order = in.readUnsignedByte();
        if (order > 1) throw new IllegalArgumentException("unknown byte order");
        int length = in.readInt();
        if (length < 0 || length > RtRenderIrSection.MAX_SECTION_BYTES
                || length > in.available()) {
            throw new IllegalArgumentException("section buffer exceeds encoded bounds");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(order == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    }

    private static long readNonNegativeLong(DataInputStream in, String field) throws IOException {
        long value = in.readLong();
        if (value < 0L) throw new IllegalArgumentException(field + " must be non-negative");
        return value;
    }

    private static long readNonZeroLong(DataInputStream in, String field) throws IOException {
        long value = in.readLong();
        if (value == 0L) throw new IllegalArgumentException(field + " must be non-zero");
        return value;
    }
}
