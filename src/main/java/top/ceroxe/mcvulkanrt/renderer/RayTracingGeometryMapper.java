package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.AccelerationStructureIndexFormat;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ResourceSlice;

/**
 * Converts one captured draw into an explicit triangle input for a BLAS build.
 *
 * <p>The mapper deliberately accepts only the portable subset whose byte addressing is provable
 * from the captured command state. It does not inspect Minecraft categories, decode arbitrary
 * shaders, or invent a position stream. Unsupported topology, instancing, formats, and missing
 * content versions are rejected before an RT command can be recorded.</p>
 */
public final class RayTracingGeometryMapper {
    private RayTracingGeometryMapper() {
    }

    /** Exact shader-reflection result identifying the position attribute. */
    public record PositionBinding(int slot, String name, int column) {
        public PositionBinding {
            if (slot < 0 || slot >= 16 || column < 0) throw new IllegalArgumentException("invalid position binding");
            name = Objects.requireNonNull(name, "name");
            if (name.isBlank()) throw new IllegalArgumentException("position binding name is blank");
        }
    }

    /** Stable key used by the bounded AS planner; content versions are part of identity. */
    public record GeometryKey(
            SemanticResourceId vertexBuffer,
            long vertexContentVersion,
            long vertexOffset,
            long vertexLength,
            SemanticResourceId indexBuffer,
            long indexContentVersion,
            long indexOffset,
            long indexLength,
            SemanticDrawState.IndexEncoding indexEncoding,
            int vertexStride,
            int vertexCount,
            int elementCount,
            int baseVertex,
            PipelineState.PrimitiveTopology topology,
            PositionBinding position
    ) {
        /** Compatibility constructor for pre-topology keys (triangle-list semantics). */
        public GeometryKey(SemanticResourceId vertexBuffer, long vertexContentVersion, long vertexOffset,
                long vertexLength, SemanticResourceId indexBuffer, long indexContentVersion, long indexOffset,
                long indexLength, SemanticDrawState.IndexEncoding indexEncoding, int vertexStride, int vertexCount,
                int elementCount, int baseVertex, PositionBinding position) {
            this(vertexBuffer, vertexContentVersion, vertexOffset, vertexLength, indexBuffer, indexContentVersion,
                    indexOffset, indexLength, indexEncoding, vertexStride, vertexCount, elementCount, baseVertex,
                    PipelineState.PrimitiveTopology.TRIANGLES, position);
        }

        public GeometryKey {
            Objects.requireNonNull(vertexBuffer, "vertexBuffer");
            Objects.requireNonNull(topology, "topology");
            Objects.requireNonNull(position, "position");
            if (vertexContentVersion < 0L || indexContentVersion < 0L || vertexOffset < 0L
                    || vertexLength <= 0L || indexOffset < 0L || indexLength < 0L
                    || vertexStride < 12 || vertexCount < 3 || elementCount < 3 || baseVertex < 0) {
                throw new IllegalArgumentException("invalid RT geometry key");
            }
            if (indexBuffer == null && (indexContentVersion != 0L || indexOffset != 0L || indexLength != 0L
                    || indexEncoding != null)) {
                throw new IllegalArgumentException("non-indexed geometry has index state");
            }
            if (indexBuffer != null && indexEncoding == null) {
                throw new IllegalArgumentException("indexed geometry lacks an index encoding");
            }
        }
    }

    /** Immutable geometry plus its content-sensitive cache key and full shader source slice. */
    public record MappedGeometry(GeometryKey key, AccelerationStructureTriangleGeometry geometry,
            ShaderGeometry shaderGeometry, java.util.Optional<DerivedIndex> derivedIndex) {
        public MappedGeometry(GeometryKey key, AccelerationStructureTriangleGeometry geometry,
                ShaderGeometry shaderGeometry) {
            this(key, geometry, shaderGeometry, java.util.Optional.empty());
        }

        public MappedGeometry {
            key = Objects.requireNonNull(key, "key");
            geometry = Objects.requireNonNull(geometry, "geometry");
            shaderGeometry = Objects.requireNonNull(shaderGeometry, "shaderGeometry");
            derivedIndex = Objects.requireNonNull(derivedIndex, "derivedIndex");
            ResourceSlice.BufferSlice positions = geometry.vertices();
            ResourceSlice.BufferSlice shaderVertices = shaderGeometry.vertices();
            if (!sameResourceGeneration(positions, shaderVertices)) {
                throw new IllegalArgumentException("BLAS positions and shader vertices use different resources");
            }
            long relativePosition = Math.subtractExact(positions.range().offsetBytes(),
                    shaderVertices.range().offsetBytes());
            if (relativePosition != shaderGeometry.positionOffsetBytes()
                    || !positions.range().fitsWithin(shaderVertices.range().endExclusive())) {
                throw new IllegalArgumentException("BLAS position slice is not contained by shader vertex source");
            }
        }

        private static boolean sameResourceGeneration(ResourceSlice.BufferSlice first,
                ResourceSlice.BufferSlice second) {
            var left = first.resource();
            var right = second.resource();
            return left.id().equals(right.id()) && left.version().equals(right.version())
                    && left.byteSize() == right.byteSize() && left.usage().equals(right.usage());
        }

    }

    /** Backend-owned index expansion derived only from the captured topology and source indices. */
    public record DerivedIndex(BufferResource resource, ResourceSlice.BufferSlice slice,
            ByteBuffer bytes, long contentVersion) {
        public DerivedIndex {
            resource = Objects.requireNonNull(resource, "resource");
            slice = Objects.requireNonNull(slice, "slice");
            bytes = Objects.requireNonNull(bytes, "bytes").slice().order(ByteOrder.nativeOrder()).asReadOnlyBuffer();
            if (!resource.id().equals(slice.resource().id()) || resource.version().value() != contentVersion
                    || !resource.usage().contains(BufferUsage.INDEX)
                    || !resource.usage().contains(BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT)
                    || bytes.remaining() != slice.range().lengthBytes() || contentVersion < 0L) {
                throw new IllegalArgumentException("invalid derived topology index resource");
            }
        }

        @Override public ByteBuffer bytes() { return bytes.duplicate().order(ByteOrder.nativeOrder()); }
    }

    /** Full captured vertex slice retained for shader attribute reconstruction. */
    public record ShaderGeometry(ResourceSlice.BufferSlice vertices, long positionOffsetBytes) {
        public ShaderGeometry {
            vertices = Objects.requireNonNull(vertices, "vertices");
            if (positionOffsetBytes < 0L || positionOffsetBytes >= vertices.range().lengthBytes()) {
                throw new IllegalArgumentException("position offset is outside shader vertex slice");
            }
        }

    }

    /**
     * Maps only exact triangle draws. The supplied position binding must come from validated
     * RT shader reflection; passing a name guessed from Minecraft conventions is intentionally
     * outside this method's contract.
     */
    public static MappedGeometry map(RendererApiResourceTable resources, SemanticDrawState state,
            int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding, PositionBinding position) {
        return map(resources, state, baseVertex, firstElement, elementCount, instanceCount, firstInstance,
                indexed, indexEncoding, position, null);
    }

    /**
     * Maps a draw with an optional owned-byte view.  The view is used only to tighten indexed
     * shader-source ranges from the maximum referenced index; the API index buffer remains the
     * authoritative execution input.  Keeping this refinement at the geometry boundary prevents
     * a reusable arena's untouched tail from becoming an artificial frame dependency.
     */
    private static MappedGeometry map(RendererApiResourceTable resources, SemanticDrawState state,
            int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance,
            boolean indexed, SemanticDrawState.IndexEncoding indexEncoding, PositionBinding position,
            SemanticAssetView assets) {
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(position, "position");
        PipelineState pipeline = state.pipeline();
        PipelineState.PrimitiveTopology topology = pipeline.topology();
        boolean expandTopology = topology != PipelineState.PrimitiveTopology.TRIANGLES;
        if (topology != PipelineState.PrimitiveTopology.TRIANGLES
                && topology != PipelineState.PrimitiveTopology.TRIANGLE_STRIP
                && topology != PipelineState.PrimitiveTopology.TRIANGLE_FAN
                && topology != PipelineState.PrimitiveTopology.QUADS) {
            throw new IllegalArgumentException("RT geometry cannot represent topology without a triangle expansion: " + topology);
        }
        if (instanceCount != 1 || firstInstance != 0) {
            throw new IllegalArgumentException("instanced draws require explicit TLAS instance capture");
        }
        int effectiveElementCount = topology == PipelineState.PrimitiveTopology.QUADS
                ? elementCount - elementCount % 4 : elementCount;
        if (effectiveElementCount < 3 || firstElement < 0 || baseVertex < 0
                || topology == PipelineState.PrimitiveTopology.QUADS && effectiveElementCount < 4) {
            throw new IllegalArgumentException("draw range cannot be represented as complete triangles");
        }
        if (indexed && indexEncoding == null) {
            throw new IllegalArgumentException("indexed draw lacks an index encoding");
        }
        if (!indexed && indexEncoding != null) {
            throw new IllegalArgumentException("non-indexed draw carries an index encoding");
        }
        // The mapped vertex slice begins at baseVertex for indexed draws.  The API then sees the
        // exact original index bytes while index zero addresses that rebased slice, preserving
        // OpenGL's base-vertex contract without rewriting the index buffer.
        if (state.vertexBufferCount() == 0) throw new IllegalArgumentException("draw has no vertex buffer");
        VertexLayout layout = null;
        SemanticResourceId vertexId = null;
        long vertexOffset = 0L;
        long vertexLength = 0L;
        for (int index = 0; index < state.vertexBufferCount(); ++index) {
            if (state.vertexBufferSlot(index) != position.slot()) continue;
            vertexId = state.vertexBufferResource(index);
            vertexOffset = state.vertexBufferOffset(index);
            vertexLength = state.vertexBufferLength(index);
            layout = pipeline.vertexBindings().stream()
                    .filter(binding -> binding.slot() == position.slot())
                    .map(PipelineState.VertexBinding::layout).findFirst().orElse(null);
            break;
        }
        if (layout == null || vertexId == null) throw new IllegalArgumentException("position vertex binding is absent");
        VertexLayout.Attribute attribute = layout.attributes().stream()
                .filter(value -> value.name().equals(position.name()) && value.column() == position.column())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("position attribute is absent"));
        if (layout.stepRate() != 0 || attribute.offset() < 0
                || (attribute.format() != SemanticFormat.RGB32_FLOAT
                && attribute.format() != SemanticFormat.RGBA32_FLOAT)) {
            throw new IllegalArgumentException("position attribute is not a tightly addressable float3");
        }
        long vertexStart = indexed ? baseVertex : firstElement;
        long positionOffset = Math.addExact(vertexOffset,
                Math.addExact(Math.multiplyExact(vertexStart, (long) layout.stride()), attribute.offset()));
        long available = Math.subtractExact(vertexLength, Math.subtractExact(positionOffset, vertexOffset));
        if (available < 0L) throw new IllegalArgumentException("position range precedes vertex slice");
        int vertexCount;
        long geometryBytes;
        if (indexed) {
            vertexCount = Math.toIntExact(available / layout.stride());
            geometryBytes = Math.multiplyExact((long) vertexCount, layout.stride());
        } else {
            vertexCount = effectiveElementCount;
            geometryBytes = Math.multiplyExact((long) effectiveElementCount, layout.stride());
        }
        if (vertexCount < 3 || geometryBytes > available) throw new IllegalArgumentException("position range exceeds vertex slice");

        SemanticResourceId indexId = state.indexBuffer();
        long indexVersion = 0L;
        long indexOffset = 0L;
        long indexLength = 0L;
        ResourceSlice.BufferSlice indices = null;
        AccelerationStructureIndexFormat apiIndexFormat = null;
        int[] sourceIndexValues = null;
        if (indexed) {
            if (indexId == null || state.indexEncoding() != indexEncoding) {
                throw new IllegalArgumentException("indexed draw has no exact index binding");
            }
            int indexBytes = indexEncoding.bytes();
            indexOffset = Math.multiplyExact((long) firstElement, indexBytes);
            indexLength = Math.multiplyExact((long) effectiveElementCount, indexBytes);
            resources.buffer(indexId).requireContained(new ByteRange(indexOffset, indexLength));
            indices = new ResourceSlice.BufferSlice(resources.buffer(indexId), new ByteRange(indexOffset, indexLength));
            apiIndexFormat = indexEncoding == SemanticDrawState.IndexEncoding.UINT16
                    ? AccelerationStructureIndexFormat.UINT16 : AccelerationStructureIndexFormat.UINT32;
            indexVersion = resources.contentVersion(indexId);
            if (indexVersion < 0L) throw new IllegalArgumentException("index content was not captured");
        }
        if (indexed && (assets != null || expandTopology)) {
            if (assets == null) throw new IllegalArgumentException("topology expansion requires owned index bytes");
            if (indexLength > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("indexed draw index range is too large to inspect");
            }
            SemanticContentSlice indexSlice = new SemanticContentSlice(indexId, 0, indexOffset, indexLength);
            if (!assets.hasKnownContent(indexSlice)) {
                throw new IllegalArgumentException("indexed draw index bytes are not owned: " + indexSlice);
            }
            ByteBuffer indexBytes = ByteBuffer.allocate(Math.toIntExact(indexLength))
                    .order(ByteOrder.LITTLE_ENDIAN);
            assets.readKnown(indexSlice, indexBytes);
            indexBytes.flip();
            long maximumIndex = 0L;
            sourceIndexValues = new int[effectiveElementCount];
            for (int index = 0; index < effectiveElementCount; ++index) {
                long value = indexEncoding == SemanticDrawState.IndexEncoding.UINT16
                        ? Short.toUnsignedLong(indexBytes.getShort())
                        : Integer.toUnsignedLong(indexBytes.getInt());
                if (value > Integer.MAX_VALUE) throw new IllegalArgumentException("index value exceeds bounded expansion");
                sourceIndexValues[index] = (int) value;
                maximumIndex = Math.max(maximumIndex, value);
            }
            if (maximumIndex >= vertexCount) {
                throw new IllegalArgumentException("indexed draw references a vertex outside its binding: maxIndex="
                        + maximumIndex + " vertexCount=" + vertexCount);
            }
            vertexCount = Math.toIntExact(Math.addExact(maximumIndex, 1L));
            geometryBytes = Math.multiplyExact((long) vertexCount, layout.stride());
        }
        long vertexVersion = resources.contentVersion(vertexId);
        if (vertexVersion < 0L) throw new IllegalArgumentException("vertex content was not captured");
        ResourceSlice.BufferSlice vertices = new ResourceSlice.BufferSlice(resources.buffer(vertexId),
                new ByteRange(positionOffset, geometryBytes));
        java.util.Optional<DerivedIndex> derivedIndex = java.util.Optional.empty();
        if (expandTopology) {
            int sourceCount = effectiveElementCount;
            int triangleIndexCount = expandedIndexCount(topology, sourceCount);
            ByteBuffer expanded = ByteBuffer.allocateDirect(Math.multiplyExact(triangleIndexCount, Integer.BYTES))
                    .order(ByteOrder.nativeOrder());
            appendExpandedIndices(expanded, topology, sourceCount, sourceIndexValues);
            expanded.flip();
            long derivedVersion = derivedContentVersion(vertexVersion, indexVersion, topology,
                    firstElement, effectiveElementCount);
            long derivedIdValue = derivedResourceId(vertexId, indexId, vertexVersion, indexVersion, topology,
                    firstElement, effectiveElementCount);
            BufferResource derivedResource = new BufferResource(
                    new top.ceroxe.rt.renderer.api.RenderResourceId(derivedIdValue),
                    new ResourceVersion(derivedVersion), expanded.remaining(),
                    Set.of(BufferUsage.INDEX, BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT,
                            BufferUsage.COPY_DESTINATION, BufferUsage.COPY_SOURCE));
            ResourceSlice.BufferSlice derivedSlice = new ResourceSlice.BufferSlice(derivedResource,
                    new ByteRange(0L, expanded.remaining()));
            derivedIndex = java.util.Optional.of(new DerivedIndex(derivedResource, derivedSlice, expanded, derivedVersion));
            indices = derivedSlice;
            apiIndexFormat = AccelerationStructureIndexFormat.UINT32;
        }
        int mappedIndexCount = indices == null ? 0 : expandTopology
                ? expandedIndexCount(topology, elementCount) : elementCount;
        AccelerationStructureTriangleGeometry geometry = new AccelerationStructureTriangleGeometry(vertices,
                layout.stride(), vertexCount, indices, apiIndexFormat, mappedIndexCount);
        GeometryKey key = new GeometryKey(vertexId, vertexVersion, positionOffset, geometryBytes,
                indexId, indexVersion, indexOffset, indexLength, indexEncoding, layout.stride(), vertexCount,
                effectiveElementCount, baseVertex, topology, position);
        long shaderVertexOffset = assets == null || !indexed ? vertexOffset : positionOffset;
        long shaderVertexLength = assets == null || !indexed ? vertexLength : geometryBytes;
        ResourceSlice.BufferSlice shaderVertices = new ResourceSlice.BufferSlice(resources.buffer(vertexId),
                new ByteRange(shaderVertexOffset, shaderVertexLength));
        return new MappedGeometry(key, geometry,
                new ShaderGeometry(shaderVertices, Math.subtractExact(positionOffset, shaderVertexOffset)), derivedIndex);
    }

    private static int expandedIndexCount(PipelineState.PrimitiveTopology topology, int elementCount) {
        long triangles = switch (topology) {
            case TRIANGLE_STRIP, TRIANGLE_FAN -> elementCount - 2L;
            case QUADS -> (elementCount / 4L) * 2L;
            default -> throw new IllegalArgumentException("topology expansion is not supported: " + topology);
        };
        return Math.toIntExact(Math.multiplyExact(triangles, 3L));
    }

    private static void appendExpandedIndices(ByteBuffer target, PipelineState.PrimitiveTopology topology,
            int elementCount, int[] source) {
        for (int triangle = 0; triangle < expandedIndexCount(topology, elementCount) / 3; triangle++) {
            int a;
            int b;
            int c;
            if (topology == PipelineState.PrimitiveTopology.QUADS) {
                int base = (triangle / 2) * 4;
                a = triangle % 2 == 0 ? base : base;
                b = triangle % 2 == 0 ? base + 1 : base + 2;
                c = triangle % 2 == 0 ? base + 2 : base + 3;
            } else if (topology == PipelineState.PrimitiveTopology.TRIANGLE_FAN) {
                a = 0;
                b = triangle + 1;
                c = triangle + 2;
            } else {
                a = triangle;
                b = triangle + 1;
                c = triangle + 2;
                if ((triangle & 1) != 0) { int swap = a; a = b; b = swap; }
            }
            target.putInt(source == null ? a : source[a]);
            target.putInt(source == null ? b : source[b]);
            target.putInt(source == null ? c : source[c]);
        }
    }

    private static long derivedContentVersion(long vertexVersion, long indexVersion,
            PipelineState.PrimitiveTopology topology, int firstElement, int elementCount) {
        long value = mix(vertexVersion ^ Long.rotateLeft(indexVersion, 17) ^ topology.ordinal(),
                ((long) firstElement << 32) ^ elementCount);
        value &= Long.MAX_VALUE;
        return value == 0L ? 1L : value;
    }

    private static long derivedResourceId(SemanticResourceId vertex, SemanticResourceId index,
            long vertexVersion, long indexVersion, PipelineState.PrimitiveTopology topology,
            int firstElement, int elementCount) {
        long value = 0x6f20_0000_0000_0000L ^ vertex.value();
        value = mix(value ^ (index == null ? 0L : index.value()), vertexVersion);
        value = mix(value ^ indexVersion ^ topology.ordinal(), ((long) firstElement << 32) ^ elementCount);
        value &= 0x0fff_ffff_ffff_ffffL;
        return 0x6f20_0000_0000_0000L | (value == 0L ? 1L : value);
    }

    private static long mix(long value, long component) {
        value ^= component + 0x9E3779B97F4A7C15L + (value << 6) + (value >>> 2);
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        return value ^ (value >>> 31);
    }

    /**
     * Maps the frozen capture record without reconstructing a second semantic state object.
     * This is the normal RT path: the record contains the exact vertex/index slices that were
     * observed at the physical draw boundary.
     */
    public static MappedGeometry map(RendererApiResourceTable resources,
            SemanticWorldFrame.Draw draw, PositionBinding position) {
        Objects.requireNonNull(draw, "draw");
        return map(resources, new CapturedDrawState(draw), draw.baseVertex(), draw.firstElement(),
                draw.elementCount(), draw.instanceCount(), draw.firstInstance(), draw.indexed(),
                draw.indexEncoding(), position);
    }

    /** Maps exact captured triangle-list, strip, fan, or quad topology using a bounded derived index stream. */
    public static MappedGeometry map(RendererApiResourceTable resources,
            SemanticWorldFrame.Draw draw, PositionBinding position, SemanticAssetView assets) {
        Objects.requireNonNull(draw, "draw");
        Objects.requireNonNull(assets, "assets");
        return map(resources, new CapturedDrawState(draw), draw.baseVertex(), draw.firstElement(),
                draw.elementCount(), draw.instanceCount(), draw.firstInstance(), draw.indexed(),
                draw.indexEncoding(), position, assets);
    }

    private static final class CapturedDrawState implements SemanticDrawState {
        private final SemanticWorldFrame.Draw draw;

        private CapturedDrawState(SemanticWorldFrame.Draw draw) {
            this.draw = draw;
        }

        @Override public PipelineState pipeline() { return draw.pipeline(); }
        @Override public int vertexBufferCount() { return draw.vertexBuffers().size(); }
        @Override public int vertexBufferSlot(int index) { return draw.vertexBuffers().get(index).slot(); }
        @Override public SemanticResourceId vertexBufferResource(int index) {
            return draw.vertexBuffers().get(index).resource();
        }
        @Override public long vertexBufferOffset(int index) { return draw.vertexBuffers().get(index).offset(); }
        @Override public long vertexBufferLength(int index) { return draw.vertexBuffers().get(index).length(); }
        @Override public SemanticResourceId indexBuffer() { return draw.indexBuffer(); }
        @Override public IndexEncoding indexEncoding() { return draw.indexEncoding(); }
        @Override public int uniformCount() { return draw.uniforms().size(); }
        @Override public String uniformName(int index) { return draw.uniforms().get(index).name(); }
        @Override public SemanticResourceId uniformResource(int index) {
            return draw.uniforms().get(index).resource();
        }
        @Override public long uniformOffset(int index) { return draw.uniforms().get(index).offset(); }
        @Override public long uniformLength(int index) { return draw.uniforms().get(index).length(); }
        @Override public int textureCount() { return draw.textures().size(); }
        @Override public String textureName(int index) { return draw.textures().get(index).name(); }
        @Override public SemanticResourceId textureView(int index) {
            return draw.textures().get(index).textureView();
        }
        @Override public SemanticResourceId sampler(int index) { return draw.textures().get(index).sampler(); }
        @Override public boolean scissorEnabled() { return draw.scissorEnabled(); }
        @Override public int scissorX() { return draw.scissorX(); }
        @Override public int scissorY() { return draw.scissorY(); }
        @Override public int scissorWidth() { return draw.scissorWidth(); }
        @Override public int scissorHeight() { return draw.scissorHeight(); }
    }
}
