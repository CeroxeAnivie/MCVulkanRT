package top.ceroxe.mcvulkanrt.renderer;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;

/** Exact ABI mapping for one BLAS containing multiple ordered geometry segments. */
public final class G3MultiGeometryAbi {
    private static final int MAX_GEOMETRIES = 1024;
    private G3MultiGeometryAbi() {}

    public static Layout validate(List<Segment> segments) {
        List<Segment> checked = List.copyOf(Objects.requireNonNull(segments, "segments"));
        if (checked.isEmpty()) throw new IllegalArgumentException("multi-geometry BLAS is empty");
        if (checked.size() > MAX_GEOMETRIES) throw new IllegalArgumentException("multi-geometry BLAS exceeds bound");
        Set<Integer> slots = new HashSet<>();
        for (int index = 0; index < checked.size(); index++) {
            Segment segment = checked.get(index);
            if (segment.geometryIndex() != index || segment.metadataSlot() != index
                    || segment.vertexOffset() < 0L || segment.indexOffset() < 0L
                    || segment.vertexBytes() <= 0L || segment.indexBytes() < 0L
                    || !slots.add(segment.metadataSlot())) {
                throw new IllegalArgumentException("geometry order, metadata slot, and shader index diverge at " + index);
            }
        }
        return new Layout(checked);
    }

    /**
     * Cross-checks the ABI metadata against the exact geometry list carried by a BLAS build.
     * This is the stage-4 package-only boundary: no segment may describe bytes different from
     * the RTAPI command, and no geometry may move to another shader/metadata ordinal.
     */
    public static Layout validate(List<Segment> segments,
            List<AccelerationStructureTriangleGeometry> geometries) {
        Layout layout = validate(segments);
        List<AccelerationStructureTriangleGeometry> checked = List.copyOf(
                Objects.requireNonNull(geometries, "geometries"));
        if (checked.size() != layout.segments().size()) {
            throw new IllegalArgumentException("geometry metadata count does not match BLAS geometry count");
        }
        for (int index = 0; index < checked.size(); index++) {
            Segment segment = layout.forShaderGeometryIndex(index);
            AccelerationStructureTriangleGeometry geometry = Objects.requireNonNull(checked.get(index),
                    "geometry[" + index + "]");
            long vertexOffset = geometry.vertices().range().offsetBytes();
            long vertexBytes = geometry.vertices().range().lengthBytes();
            long indexOffset = geometry.indices().map(value -> value.range().offsetBytes()).orElse(0L);
            long indexBytes = geometry.indices().map(value -> value.range().lengthBytes()).orElse(0L);
            if (geometry.indices().isPresent() != geometry.indexFormat().isPresent()
                    || geometry.indices().isPresent()
                    && indexBytes != (long) geometry.indexCount() * geometry.indexFormat().orElseThrow().byteSize()) {
                throw new IllegalArgumentException("index range and index format disagree at index " + index);
            }
            if (segment.vertexOffset() != vertexOffset || segment.vertexBytes() != vertexBytes
                    || segment.indexOffset() != indexOffset || segment.indexBytes() != indexBytes) {
                throw new IllegalArgumentException("geometry range does not match metadata at index " + index);
            }
        }
        return layout;
    }

    /** Validates both the command's ordered geometry list and its destination before execution. */
    public static Layout validate(BuildBottomLevelAccelerationStructureCommand command,
            List<Segment> segments) {
        Objects.requireNonNull(command, "command");
        return validate(segments, command.geometries());
    }

    public record Segment(long vertexOffset, long vertexBytes, long indexOffset, long indexBytes,
            int metadataSlot, int geometryIndex) {
        public Segment {
            if (vertexOffset < 0L || vertexBytes <= 0L || indexOffset < 0L || indexBytes < 0L
                    || metadataSlot < 0 || geometryIndex < 0) throw new IllegalArgumentException("invalid geometry segment");
        }
    }

    public record Layout(List<Segment> segments) {
        public Layout { segments = List.copyOf(Objects.requireNonNull(segments, "segments")); }
        public Segment forShaderGeometryIndex(int geometryIndex) {
            if (geometryIndex < 0 || geometryIndex >= segments.size()) throw new IllegalArgumentException("geometry index out of bounds");
            Segment segment = segments.get(geometryIndex);
            if (segment.geometryIndex() != geometryIndex || segment.metadataSlot() != geometryIndex) {
                throw new IllegalStateException("validated geometry ABI changed after construction");
            }
            return segment;
        }
    }
}
