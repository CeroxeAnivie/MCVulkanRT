package top.ceroxe.mcvulkanrt.renderer.scene;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Stable binary transport for a {@link SectionRenderTrace} failure artifact or headless IPC payload. */
public final class SectionRenderTraceCodec {
    private static final int MAGIC = 0x4D435254; // MCRT
    private static final int LEGACY_FORMAT_VERSION_2 = 2;
    private static final int LEGACY_FORMAT_VERSION_3 = 3;
    private static final int MAX_QUADS = 1_000_000;

    private SectionRenderTraceCodec() {
    }

    public static void write(SectionRenderTrace trace, OutputStream output) throws IOException {
        Objects.requireNonNull(trace, "trace");
        Objects.requireNonNull(output, "output");
        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(MAGIC);
        data.writeInt(trace.formatVersion());
        data.writeByte(trace.source().ordinal());
        data.writeInt(trace.key().x());
        data.writeInt(trace.key().y());
        data.writeInt(trace.key().z());
        data.writeLong(trace.contentRevision());
        data.writeInt(trace.quads().size());
        for (SectionRenderTrace.Quad quad : trace.quads()) {
            data.writeInt(quad.layer());
            data.writeInt(quad.voxelTypeId());
            data.writeInt(quad.textureId());
            data.writeInt(quad.materialFlags());
            writeInts(data, quad.positions());
            data.writeInt(quad.normalOct16());
            writeInts(data, quad.uv0());
            writeInts(data, quad.colors());
            writeInts(data, quad.lightmaps());
            data.writeInt(quad.sourceBlockIndex());
            data.writeInt(quad.faceDirection());
            data.writeInt(quad.tintIndex());
            writeInts(data, quad.shadeFactors());
            data.writeInt(quad.mediumTypeId());
            data.writeInt(quad.mediumAmount());
            data.writeInt(quad.fluidFlowX());
            data.writeInt(quad.fluidFlowZ());
            data.writeInt(quad.fluidOverlay());
            writeInts(data, quad.fluidHeights());
        }
        data.flush();
    }

    public static SectionRenderTrace read(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        DataInputStream data = new DataInputStream(input);
        if (data.readInt() != MAGIC) {
            throw new IOException("not an MCVulkanRT section trace");
        }
        int formatVersion = data.readInt();
        if (formatVersion != LEGACY_FORMAT_VERSION_2
                && formatVersion != LEGACY_FORMAT_VERSION_3
                && formatVersion != SectionRenderTrace.FORMAT_VERSION) {
            throw new IOException("unsupported section trace format: " + formatVersion);
        }
        int sourceOrdinal = data.readUnsignedByte();
        SectionRenderTrace.Source[] sources = SectionRenderTrace.Source.values();
        if (sourceOrdinal >= sources.length) {
            throw new IOException("unknown section trace source: " + sourceOrdinal);
        }
        SectionKey key = new SectionKey(data.readInt(), data.readInt(), data.readInt());
        long contentRevision = data.readLong();
        int count = data.readInt();
        if (count < 0 || count > MAX_QUADS) {
            throw new IOException("section trace quad count outside allowed range: " + count);
        }
        List<SectionRenderTrace.Quad> quads = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int layer = data.readInt();
            int voxelTypeId = data.readInt();
            int textureId = data.readInt();
            int materialFlags = data.readInt();
            int[] positions = readInts(data, 12);
            int normalOct16 = data.readInt();
            int[] uv0 = readInts(data, 8);
            int[] colors = readInts(data, 4);
            int[] lightmaps = readInts(data, 4);
            int sourceBlockIndex = formatVersion >= 3 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int faceDirection = formatVersion >= 3 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int tintIndex = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int[] shadeFactors = formatVersion >= 4 ? readInts(data, 4) : unknown(4);
            int mediumTypeId = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int mediumAmount = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int fluidFlowX = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int fluidFlowZ = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int fluidOverlay = formatVersion >= 4 ? data.readInt() : SectionRenderTrace.UNKNOWN;
            int[] fluidHeights = formatVersion >= 4 ? readInts(data, 4) : unknown(4);
            quads.add(new SectionRenderTrace.Quad(
                    layer, voxelTypeId, textureId, materialFlags, positions, normalOct16,
                    uv0, colors, lightmaps, sourceBlockIndex, faceDirection,
                    tintIndex, shadeFactors, mediumTypeId, mediumAmount, fluidFlowX, fluidFlowZ,
                    fluidOverlay, fluidHeights
            ));
        }
        try {
            return new SectionRenderTrace(
                    SectionRenderTrace.FORMAT_VERSION, sources[sourceOrdinal], key, contentRevision, quads
            );
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid section trace payload", invalid);
        }
    }

    private static void writeInts(DataOutputStream output, int[] values) throws IOException {
        for (int value : values) {
            output.writeInt(value);
        }
    }

    private static int[] readInts(DataInputStream input, int length) throws IOException {
        int[] values = new int[length];
        for (int index = 0; index < length; index++) {
            values[index] = input.readInt();
        }
        return values;
    }

    private static int[] unknown(int length) {
        int[] values = new int[length];
        java.util.Arrays.fill(values, SectionRenderTrace.UNKNOWN);
        return values;
    }
}
