package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Encodes the small, platform-independent record consumed by a generic closest-hit shader.
 *
 * <p>The AS builder receives a position-only slice, while the closest-hit shader must read the
 * complete captured vertex record in order to recover every raster attribute.  Both facts are
 * therefore published: the descriptor range is the full shader source, and the metadata contains
 * the position offset within that source.  These are generic byte-addressing facts, not Minecraft
 * semantics.  The record is indexed by the explicit RT instance custom index and never rewrites
 * or relocates captured vertex/index bytes.</p>
 */
public final class RendererApiRtGeometryMetadata {
    /** Twelve 32-bit words: four scalar facts, three 64-bit byte facts, flags, and padding. */
    public static final int RECORD_BYTES = 48;
    public static final int INDEX_NONE = 0;
    public static final int INDEX_UINT16 = 1;
    public static final int INDEX_UINT32 = 2;

    private RendererApiRtGeometryMetadata() {
    }

    /**
     * Encodes a complete bounded metadata array. Unused records are zeroed and must never be
     * addressed by a submitted instance. Duplicate custom indices are accepted only when their
     * exact geometry facts agree, which makes retries and repeated geometry deterministic.
     */
    public static ByteBuffer encode(List<RayTracingGeometryMapper.MappedGeometry> geometries,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs, int maximumRecords) {
        Objects.requireNonNull(geometries, "geometries");
        Objects.requireNonNull(drawInputs, "drawInputs");
        if (geometries.isEmpty() || geometries.size() != drawInputs.size() || maximumRecords <= 0) {
            throw new IllegalArgumentException("geometry metadata inputs are incomplete");
        }
        int bytes = Math.multiplyExact(maximumRecords, RECORD_BYTES);
        ByteBuffer result = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        Map<Integer, Record> records = new HashMap<>();
        for (int index = 0; index < geometries.size(); ++index) {
            int customIndex = drawInputs.get(index).customIndex();
            if (customIndex < 0 || customIndex >= maximumRecords) {
                throw new IllegalArgumentException("RT custom index exceeds geometry metadata capacity: " + customIndex);
            }
            Record value = from(geometries.get(index));
            Record previous = records.putIfAbsent(customIndex, value);
            if (previous != null && !previous.equals(value)) {
                throw new IllegalArgumentException("one RT custom index maps to different geometry metadata: "
                        + customIndex);
            }
        }
        for (Map.Entry<Integer, Record> entry : records.entrySet()) {
            int offset = Math.multiplyExact(entry.getKey(), RECORD_BYTES);
            Record value = entry.getValue();
            result.putInt(offset, value.vertexStrideBytes());
            result.putInt(offset + 4, value.vertexCount());
            result.putInt(offset + 8, value.indexCount());
            result.putInt(offset + 12, value.indexEncoding());
            result.putLong(offset + 16, value.positionOffsetBytes());
            result.putLong(offset + 24, value.vertexRangeBytes());
            result.putLong(offset + 32, value.indexRangeBytes());
            result.putInt(offset + 40, value.flags());
            result.putInt(offset + 44, 0);
        }
        result.position(0);
        return result;
    }

    /**
     * Encodes records whose vertex/index bytes live in the provider-owned geometry arenas.
     * The original captured ranges remain the source of truth; only their destination byte
     * offsets are added to the generic address calculation.
     */
    public static ByteBuffer encodeArena(List<RayTracingGeometryMapper.MappedGeometry> geometries,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs,
            List<RendererApiRtGeometryArena.Placement> placements, int maximumRecords) {
        Objects.requireNonNull(placements, "placements");
        if (geometries.size() != placements.size()) {
            throw new IllegalArgumentException("geometry arena placement count differs");
        }
        int bytes = Math.multiplyExact(maximumRecords, RECORD_BYTES);
        ByteBuffer result = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        Map<Integer, ArenaRecord> records = new HashMap<>();
        for (int index = 0; index < geometries.size(); ++index) {
            int customIndex = drawInputs.get(index).customIndex();
            if (customIndex < 0 || customIndex >= maximumRecords) {
                throw new IllegalArgumentException("RT custom index exceeds geometry metadata capacity: " + customIndex);
            }
            RendererApiRtGeometryArena.Placement placement = placements.get(index);
            Record base = from(geometries.get(index));
            ArenaRecord value = new ArenaRecord(base,
                    Math.addExact(placement.vertexOffsetBytes(), base.positionOffsetBytes()),
                    placement.indexOffsetBytes());
            ArenaRecord previous = records.putIfAbsent(customIndex, value);
            if (previous != null && !previous.equals(value)) {
                throw new IllegalArgumentException("one RT custom index maps to different geometry metadata: "
                        + customIndex);
            }
        }
        for (Map.Entry<Integer, ArenaRecord> entry : records.entrySet()) {
            int offset = Math.multiplyExact(entry.getKey(), RECORD_BYTES);
            ArenaRecord arena = entry.getValue();
            Record value = arena.base();
            result.putInt(offset, value.vertexStrideBytes());
            result.putInt(offset + 4, value.vertexCount());
            result.putInt(offset + 8, value.indexCount());
            result.putInt(offset + 12, value.indexEncoding());
            result.putLong(offset + 16, arena.positionOffsetBytes());
            result.putLong(offset + 24, value.vertexRangeBytes());
            result.putLong(offset + 32, arena.indexOffsetBytes());
            result.putInt(offset + 40, value.flags());
            result.putInt(offset + 44, 0);
        }
        result.position(0);
        return result;
    }

    private record ArenaRecord(Record base, long positionOffsetBytes, long indexOffsetBytes) {
    }

    /** Returns the ABI facts for one exact mapped geometry. */
    public static Record from(RayTracingGeometryMapper.MappedGeometry geometry) {
        Objects.requireNonNull(geometry, "geometry");
        var value = geometry.geometry();
        int encoding = value.indexFormat().isEmpty() ? INDEX_NONE
                : value.indexFormat().orElseThrow() == top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat.UINT16
                        ? INDEX_UINT16 : INDEX_UINT32;
        var shader = geometry.shaderGeometry();
        return new Record(value.vertexStrideBytes(), value.vertexCount(), value.indexCount(), encoding,
                shader.positionOffsetBytes(), shader.vertices().range().lengthBytes(),
                value.indices().map(slice -> slice.range().lengthBytes()).orElse(0L),
                value.indices().isPresent() ? 1 : 0);
    }

    /** Exact scalar fields exposed to the shader in little-endian 32-bit words. */
    public record Record(int vertexStrideBytes, int vertexCount, int indexCount, int indexEncoding,
            long positionOffsetBytes, long vertexRangeBytes, long indexRangeBytes, int flags) {
        public Record {
            if (vertexStrideBytes < 12 || vertexCount < 3 || positionOffsetBytes < 0L
                    || vertexRangeBytes <= 0L || positionOffsetBytes >= vertexRangeBytes
                    || indexCount < 0 || indexRangeBytes < 0L
                    || (indexEncoding != INDEX_NONE && indexEncoding != INDEX_UINT16
                    && indexEncoding != INDEX_UINT32)
                    || (indexEncoding == INDEX_NONE && (indexCount != 0 || indexRangeBytes != 0))
                    || (indexEncoding != INDEX_NONE && (indexCount < 3 || indexRangeBytes <= 0))) {
                throw new IllegalArgumentException("invalid captured geometry metadata");
            }
        }
    }
}
