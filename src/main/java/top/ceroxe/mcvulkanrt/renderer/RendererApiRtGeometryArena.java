package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.CopyBufferCommand;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/**
 * Packs the exact captured shader vertex/index ranges into two provider-owned buffers.
 *
 * <p>The arena is the executable bridge between arbitrary captured buffer identities and a
 * shader ABI that must remain small and stable. It performs no Minecraft classification and no
 * vertex rewriting: each range is copied verbatim with an explicit API copy command, while the
 * metadata record carries the destination offsets. A slot is reused only when its source
 * generation signature is unchanged, so steady-state frames do not repeat large transfers.</p>
 */
public final class RendererApiRtGeometryArena {
    private static final long ALIGNMENT = 16L;

    private RendererApiRtGeometryArena() {
    }

    public static Frame build(List<RayTracingGeometryMapper.MappedGeometry> geometries,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs,
            BufferResource vertexBuffer, BufferResource indexBuffer,
            Frame previous) {
        Objects.requireNonNull(geometries, "geometries");
        Objects.requireNonNull(drawInputs, "drawInputs");
        Objects.requireNonNull(vertexBuffer, "vertexBuffer");
        Objects.requireNonNull(indexBuffer, "indexBuffer");
        if (geometries.isEmpty() || geometries.size() != drawInputs.size()) {
            throw new IllegalArgumentException("geometry arena inputs are incomplete");
        }
        if (previous != null && sameSignature(previous, geometries, drawInputs)) {
            return previous.withoutCopies(previous.signature());
        }
        Signature signature = Signature.of(geometries, drawInputs);
        if (previous != null && previous.signature().equals(signature)
                && previous.vertexBuffer().byteSize() >= requiredVertexBytes(geometries)
                && previous.indexBuffer().byteSize() >= requiredIndexBytes(geometries)) {
            return previous.withoutCopies(signature);
        }

        long vertexOffset = 0L;
        long indexOffset = 0L;
        ArrayList<Placement> placements = new ArrayList<>(geometries.size());
        Map<SourceKey, Long> vertexPlacements = new HashMap<>();
        Map<SourceKey, Long> indexPlacements = new HashMap<>();
        ArrayList<CopyBufferCommand> copies = new ArrayList<>();
        for (int i = 0; i < geometries.size(); ++i) {
            RayTracingGeometryMapper.MappedGeometry geometry = geometries.get(i);
            ResourceSlice.BufferSlice sourceVertices = geometry.shaderGeometry().vertices();
            SourceKey vertexKey = SourceKey.of(sourceVertices);
            Long placedVertex = vertexPlacements.get(vertexKey);
            if (placedVertex == null) {
                placedVertex = align(vertexOffset);
                vertexPlacements.put(vertexKey, placedVertex);
                copies.add(copy(sourceVertices, vertexBuffer,
                        new ByteRange(placedVertex, sourceVertices.range().lengthBytes())));
                vertexOffset = Math.addExact(placedVertex, sourceVertices.range().lengthBytes());
            }
            ResourceSlice.BufferSlice sourceIndices = geometry.geometry().indices().orElse(null);
            long placedIndex = 0L;
            if (sourceIndices != null) {
                SourceKey indexKey = SourceKey.of(sourceIndices);
                Long existing = indexPlacements.get(indexKey);
                if (existing == null) {
                    existing = align(indexOffset);
                    indexPlacements.put(indexKey, existing);
                    copies.add(copy(sourceIndices, indexBuffer,
                            new ByteRange(existing, sourceIndices.range().lengthBytes())));
                    indexOffset = Math.addExact(existing, sourceIndices.range().lengthBytes());
                }
                placedIndex = existing;
            }
            placements.add(new Placement(placedVertex, placedIndex));
        }
        long vertexBytes = Math.max(ALIGNMENT, align(vertexOffset));
        long indexBytes = Math.max(ALIGNMENT, align(indexOffset));
        if (vertexBytes > vertexBuffer.byteSize() || indexBytes > indexBuffer.byteSize()) {
            throw new IllegalArgumentException("geometry arena capacity is smaller than the captured frame");
        }
        return new Frame(signature, vertexBuffer, indexBuffer, List.copyOf(placements), List.copyOf(copies));
    }

    /** Compares the stable geometry facts without constructing a per-frame Signature object. */
    private static boolean sameSignature(Frame previous,
            List<RayTracingGeometryMapper.MappedGeometry> geometries,
            List<RendererApiRtFrameAssembler.DrawInput> drawInputs) {
        List<RayTracingGeometryMapper.GeometryKey> keys = previous.signature().geometries();
        List<Integer> customIndices = previous.signature().customIndices();
        if (keys.size() != geometries.size() || customIndices.size() != drawInputs.size()) return false;
        for (int index = 0; index < geometries.size(); ++index) {
            if (!keys.get(index).equals(geometries.get(index).key())
                    || customIndices.get(index).intValue() != drawInputs.get(index).customIndex()) return false;
        }
        return true;
    }

    public static long requiredVertexBytes(List<RayTracingGeometryMapper.MappedGeometry> geometries) {
        Objects.requireNonNull(geometries, "geometries");
        Map<SourceKey, Boolean> seen = new HashMap<>();
        long total = 0L;
        for (RayTracingGeometryMapper.MappedGeometry geometry : geometries) {
            ResourceSlice.BufferSlice slice = geometry.shaderGeometry().vertices();
            if (seen.putIfAbsent(SourceKey.of(slice), Boolean.TRUE) == null) {
                total = Math.addExact(align(total), slice.range().lengthBytes());
            }
        }
        return Math.max(ALIGNMENT, align(total));
    }

    public static long requiredIndexBytes(List<RayTracingGeometryMapper.MappedGeometry> geometries) {
        Objects.requireNonNull(geometries, "geometries");
        Map<SourceKey, Boolean> seen = new HashMap<>();
        long total = 0L;
        for (RayTracingGeometryMapper.MappedGeometry geometry : geometries) {
            ResourceSlice.BufferSlice slice = geometry.geometry().indices().orElse(null);
            if (slice != null && seen.putIfAbsent(SourceKey.of(slice), Boolean.TRUE) == null) {
                total = Math.addExact(align(total), slice.range().lengthBytes());
            }
        }
        return Math.max(ALIGNMENT, align(total));
    }

    private static CopyBufferCommand copy(ResourceSlice.BufferSlice source, BufferResource arena,
            ByteRange destinationRange) {
        if (!source.resource().usage().contains(BufferUsage.COPY_SOURCE)) {
            throw new IllegalArgumentException("captured geometry source does not permit an exact buffer copy: "
                    + source.resource().id());
        }
        return new CopyBufferCommand(source,
                new ResourceSlice.BufferSlice(arena, destinationRange));
    }

    private static long align(long value) {
        return Math.addExact(value, ALIGNMENT - 1L) & -ALIGNMENT;
    }

    public record Placement(long vertexOffsetBytes, long indexOffsetBytes) {
        public Placement {
            if (vertexOffsetBytes < 0L || indexOffsetBytes < 0L) {
                throw new IllegalArgumentException("geometry arena placement is negative");
            }
        }
    }

    public record Frame(Signature signature, BufferResource vertexBuffer, BufferResource indexBuffer,
            List<Placement> placements, List<CopyBufferCommand> copies) {
        public Frame {
            signature = Objects.requireNonNull(signature, "signature");
            vertexBuffer = Objects.requireNonNull(vertexBuffer, "vertexBuffer");
            indexBuffer = Objects.requireNonNull(indexBuffer, "indexBuffer");
            placements = List.copyOf(Objects.requireNonNull(placements, "placements"));
            copies = List.copyOf(Objects.requireNonNull(copies, "copies"));
        }

        private Frame withoutCopies(Signature next) {
            return new Frame(next, vertexBuffer, indexBuffer, placements, List.of());
        }
    }

    public record Signature(List<RayTracingGeometryMapper.GeometryKey> geometries,
            List<Integer> customIndices) {
        public Signature {
            geometries = List.copyOf(Objects.requireNonNull(geometries, "geometries"));
            customIndices = List.copyOf(Objects.requireNonNull(customIndices, "customIndices"));
            if (geometries.size() != customIndices.size()) {
                throw new IllegalArgumentException("geometry arena signature sizes differ");
            }
        }

        private static Signature of(List<RayTracingGeometryMapper.MappedGeometry> geometries,
                List<RendererApiRtFrameAssembler.DrawInput> drawInputs) {
            ArrayList<RayTracingGeometryMapper.GeometryKey> keys = new ArrayList<>(geometries.size());
            ArrayList<Integer> indices = new ArrayList<>(drawInputs.size());
            for (int i = 0; i < geometries.size(); ++i) {
                keys.add(geometries.get(i).key());
                indices.add(drawInputs.get(i).customIndex());
            }
            return new Signature(keys, indices);
        }
    }

    private record SourceKey(ResourceGenerationKey generation, long offsetBytes, long lengthBytes) {
        private static SourceKey of(ResourceSlice.BufferSlice slice) {
            return new SourceKey(ResourceGenerationKey.of(slice.resource()),
                    slice.range().offsetBytes(), slice.range().lengthBytes());
        }
    }

    public static BufferResource createBuffer(long id, long capacity) {
        return createBuffer(id, ResourceVersion.initial(), capacity);
    }

    /**
     * Creates one generation of a stable ring-slot arena.  Replacing a slot must advance the
     * resource version; reusing the initial version would make the API see an upsert and a
     * retirement of the same generation in one transaction.
     */
    public static BufferResource createBuffer(long id, ResourceVersion version, long capacity) {
        if (id < 0L || capacity <= 0L) throw new IllegalArgumentException("invalid geometry arena buffer");
        return new BufferResource(new RenderResourceId(id), Objects.requireNonNull(version, "version"), capacity,
                EnumSet.of(BufferUsage.COPY_DESTINATION, BufferUsage.STORAGE_READ,
                        BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
    }
}
