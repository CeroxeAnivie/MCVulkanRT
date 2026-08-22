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
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceData;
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
            PositionBinding position
    ) {
        public GeometryKey {
            Objects.requireNonNull(vertexBuffer, "vertexBuffer");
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
            ShaderGeometry shaderGeometry, List<GeneratedResource> generatedResources) {
        public MappedGeometry {
            key = Objects.requireNonNull(key, "key");
            geometry = Objects.requireNonNull(geometry, "geometry");
            shaderGeometry = Objects.requireNonNull(shaderGeometry, "shaderGeometry");
            generatedResources = List.copyOf(Objects.requireNonNull(generatedResources, "generatedResources"));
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

        public MappedGeometry(GeometryKey key, AccelerationStructureTriangleGeometry geometry,
                ShaderGeometry shaderGeometry) {
            this(key, geometry, shaderGeometry, List.of());
        }

        private static boolean sameResourceGeneration(ResourceSlice.BufferSlice first,
                ResourceSlice.BufferSlice second) {
            var left = first.resource();
            var right = second.resource();
            return left.id().equals(right.id()) && left.version().equals(right.version())
                    && left.byteSize() == right.byteSize() && left.usage().equals(right.usage());
        }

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

    /** Provider-owned bytes needed to represent a topology with no captured index stream. */
    public record GeneratedResource(BufferResource resource, ByteRange destination,
            ResourceData data, boolean updateEveryFrame) {
        public GeneratedResource {
            resource = Objects.requireNonNull(resource, "resource");
            destination = Objects.requireNonNull(destination, "destination");
            data = Objects.requireNonNull(data, "data");
            resource.requireContained(destination);
            if (data.byteSize() != destination.lengthBytes()) {
                throw new IllegalArgumentException("generated resource data does not cover its destination range");
            }
        }

        public GeneratedResource(BufferResource resource, ResourceData initialData) {
            this(resource, new ByteRange(0L, resource.byteSize()), initialData, false);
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
        // Minecraft's OpenGL encoder expands QUADS into an index buffer before the physical
        // draw. At this boundary the bytes, not the source topology label, are authoritative.
        boolean generatedIndex = !indexed && (topology == PipelineState.PrimitiveTopology.TRIANGLE_FAN
                || topology == PipelineState.PrimitiveTopology.QUADS);
        if (topology != PipelineState.PrimitiveTopology.TRIANGLES
                && !(topology == PipelineState.PrimitiveTopology.QUADS && indexed)
                && !generatedIndex) {
            throw new IllegalArgumentException("RT geometry requires triangles, encoder-expanded QUADS, or a provable fan/quad index");
        }
        if (instanceCount != 1 || firstInstance != 0) {
            throw new IllegalArgumentException("instanced draws require explicit TLAS instance capture");
        }
        if (elementCount < 3 || firstElement < 0 || baseVertex < 0
                || (!generatedIndex && elementCount % 3 != 0)
                || (topology == PipelineState.PrimitiveTopology.QUADS && !indexed && elementCount % 4 != 0)) {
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
        GeneratedResource generatedIndexResource = null;
        if (indexed) {
            vertexCount = Math.toIntExact(available / layout.stride());
            geometryBytes = Math.multiplyExact((long) vertexCount, layout.stride());
        } else {
            vertexCount = elementCount;
            geometryBytes = Math.multiplyExact((long) elementCount, layout.stride());
        }
        if (vertexCount < 3 || geometryBytes > available) throw new IllegalArgumentException("position range exceeds vertex slice");

        SemanticResourceId indexId = state.indexBuffer();
        long indexVersion = 0L;
        long indexOffset = 0L;
        long indexLength = 0L;
        ResourceSlice.BufferSlice indices = null;
        AccelerationStructureIndexFormat apiIndexFormat = null;
        if (indexed) {
            if (indexId == null || state.indexEncoding() != indexEncoding) {
                throw new IllegalArgumentException("indexed draw has no exact index binding");
            }
            int indexBytes = indexEncoding.bytes();
            indexOffset = Math.multiplyExact((long) firstElement, indexBytes);
            indexLength = Math.multiplyExact((long) elementCount, indexBytes);
            resources.buffer(indexId).requireContained(new ByteRange(indexOffset, indexLength));
            indices = new ResourceSlice.BufferSlice(resources.buffer(indexId), new ByteRange(indexOffset, indexLength));
            apiIndexFormat = indexEncoding == SemanticDrawState.IndexEncoding.UINT16
                    ? AccelerationStructureIndexFormat.UINT16 : AccelerationStructureIndexFormat.UINT32;
            indexVersion = resources.contentVersion(indexId);
            if (indexVersion < 0L) throw new IllegalArgumentException("index content was not captured");
        } else if (generatedIndex) {
            int sourceElementCount = elementCount;
            int generatedIndexCount = topology == PipelineState.PrimitiveTopology.TRIANGLE_FAN
                    ? Math.multiplyExact(sourceElementCount - 2, 3)
                    : Math.multiplyExact(sourceElementCount / 4, 6);
            if (topology == PipelineState.PrimitiveTopology.QUADS && sourceElementCount % 4 != 0) {
                throw new IllegalArgumentException("non-indexed QUADS draw is not quad aligned");
            }
            generatedIndexResource = GeneratedIndexCache.get(topology, sourceElementCount);
            indexId = new SemanticResourceId(generatedIndexResource.resource().id().value());
            indexVersion = generatedIndexResource.resource().version().value();
            indexEncoding = SemanticDrawState.IndexEncoding.UINT32;
            indexOffset = 0L;
            indexLength = generatedIndexResource.resource().byteSize();
            indices = new ResourceSlice.BufferSlice(generatedIndexResource.resource(),
                    new ByteRange(0L, indexLength));
            apiIndexFormat = AccelerationStructureIndexFormat.UINT32;
            elementCount = generatedIndexCount;
        }
        if (indexed && assets != null) {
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
            for (int index = 0; index < elementCount; ++index) {
                long value = indexEncoding == SemanticDrawState.IndexEncoding.UINT16
                        ? Short.toUnsignedLong(indexBytes.getShort())
                        : Integer.toUnsignedLong(indexBytes.getInt());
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
        // A non-indexed fan or quad becomes indexed after the exact topology expansion above.
        // The API contract describes the mapped geometry, not the source draw mode: passing zero
        // here while also supplying the generated index slice makes the two fields contradictory
        // and correctly causes the API to reject the BLAS input.
        int mappedIndexCount = indices == null ? 0 : elementCount;
        AccelerationStructureTriangleGeometry geometry = new AccelerationStructureTriangleGeometry(vertices,
                layout.stride(), vertexCount, indices, apiIndexFormat, mappedIndexCount);
        GeometryKey key = new GeometryKey(vertexId, vertexVersion, positionOffset, geometryBytes,
                indexId, indexVersion, indexOffset, indexLength, indexEncoding, layout.stride(), vertexCount,
                elementCount, baseVertex, position);
        long shaderVertexOffset = assets == null || !indexed ? vertexOffset : positionOffset;
        long shaderVertexLength = assets == null || !indexed ? vertexLength : geometryBytes;
        ResourceSlice.BufferSlice shaderVertices = new ResourceSlice.BufferSlice(resources.buffer(vertexId),
                new ByteRange(shaderVertexOffset, shaderVertexLength));
        return new MappedGeometry(key, geometry,
                new ShaderGeometry(shaderVertices, Math.subtractExact(positionOffset, shaderVertexOffset)),
                generatedIndexResource == null ? List.of() : List.of(generatedIndexResource));
    }

    private static final class GeneratedIndexCache {
        private static final int MAX_ENTRIES = 32;
        private static final java.util.LinkedHashMap<IndexKey, GeneratedResource> CACHE =
                new java.util.LinkedHashMap<>(16, 0.75f, true);

        private static synchronized GeneratedResource get(PipelineState.PrimitiveTopology topology, int elementCount) {
            IndexKey key = new IndexKey(topology, elementCount);
            GeneratedResource existing = CACHE.get(key);
            if (existing != null) return existing;
            int indexCount = topology == PipelineState.PrimitiveTopology.TRIANGLE_FAN
                    ? Math.multiplyExact(elementCount - 2, 3) : Math.multiplyExact(elementCount / 4, 6);
            ByteBuffer bytes = ByteBuffer.allocate(Math.multiplyExact(indexCount, Integer.BYTES))
                    .order(ByteOrder.LITTLE_ENDIAN);
            if (topology == PipelineState.PrimitiveTopology.TRIANGLE_FAN) {
                for (int triangle = 0; triangle < elementCount - 2; ++triangle) {
                    bytes.putInt(0).putInt(triangle + 1).putInt(triangle + 2);
                }
            } else {
                for (int quad = 0; quad < elementCount / 4; ++quad) {
                    int base = quad * 4;
                    bytes.putInt(base).putInt(base + 1).putInt(base + 2)
                            .putInt(base + 2).putInt(base + 3).putInt(base);
                }
            }
            bytes.flip();
            long idValue = 0x4d435652_0000_0000L | ((long) topology.ordinal() << 32)
                    | Integer.toUnsignedLong(elementCount);
            BufferResource buffer = new BufferResource(new RenderResourceId(idValue & Long.MAX_VALUE),
                    ResourceVersion.initial(), bytes.remaining(),
                    java.util.Set.of(BufferUsage.INDEX, BufferUsage.STORAGE_READ,
                            BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT, BufferUsage.COPY_DESTINATION,
                            BufferUsage.COPY_SOURCE));
            GeneratedResource generated = new GeneratedResource(buffer, new ResourceData(bytes));
            if (CACHE.size() >= MAX_ENTRIES) CACHE.remove(CACHE.keySet().iterator().next());
            CACHE.put(key, generated);
            return generated;
        }

        private record IndexKey(PipelineState.PrimitiveTopology topology, int elementCount) {
        }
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

    /**
     * Maps line primitives from owned source bytes to a deterministic thin triangle strip.
     * RendererAPI BLAS input is triangles; relabelling a line draw would therefore create an AS
     * that disagrees with the shader-visible geometry. Unknown bytes, malformed indices, and
     * degenerate segments fail the whole frame instead of silently dropping the draw.
     */
    public static MappedGeometry map(RendererApiResourceTable resources,
            SemanticWorldFrame.Draw draw, PositionBinding position, SemanticAssetView assets) {
        Objects.requireNonNull(draw, "draw");
        Objects.requireNonNull(assets, "assets");
        PipelineState.PrimitiveTopology topology = draw.pipeline().topology();
        if (topology != PipelineState.PrimitiveTopology.LINES
                && topology != PipelineState.PrimitiveTopology.DEBUG_LINES
                && topology != PipelineState.PrimitiveTopology.DEBUG_LINE_STRIP) {
            return map(resources, new CapturedDrawState(draw), draw.baseVertex(), draw.firstElement(),
                    draw.elementCount(), draw.instanceCount(), draw.firstInstance(), draw.indexed(),
                    draw.indexEncoding(), position, assets);
        }
        if (draw.instanceCount() != 1 || draw.firstInstance() != 0 || draw.elementCount() < 2
                || (topology != PipelineState.PrimitiveTopology.DEBUG_LINE_STRIP && draw.elementCount() % 2 != 0)) {
            throw new IllegalArgumentException("line draw is not a complete, non-instanced segment stream");
        }
        if (draw.vertexBuffers().isEmpty()) throw new IllegalArgumentException("line draw has no vertex buffer");
        VertexLayout layout = draw.pipeline().vertexBindings().stream()
                .filter(binding -> binding.slot() == position.slot())
                .map(PipelineState.VertexBinding::layout).findFirst().orElse(null);
        SemanticWorldFrame.BufferBinding binding = draw.vertexBuffers().stream()
                .filter(value -> value.slot() == position.slot()).findFirst().orElse(null);
        if (layout == null || binding == null) throw new IllegalArgumentException("line position binding is absent");
        VertexLayout.Attribute attribute = layout.attributes().stream()
                .filter(value -> value.name().equals(position.name()) && value.column() == position.column())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("line position attribute is absent"));
        if (layout.stepRate() != 0 || layout.stride() < 12 || attribute.offset() < 0
                || (attribute.format() != SemanticFormat.RGB32_FLOAT
                    && attribute.format() != SemanticFormat.RGBA32_FLOAT)) {
            throw new IllegalArgumentException("line position attribute is not a tightly addressable float3");
        }
        long vertexContentVersion = resources.contentVersion(binding.resource());
        if (vertexContentVersion < 0L) throw new IllegalArgumentException("line vertex content was not captured");
        if (binding.length() <= 0L || binding.length() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("line vertex range is empty or too large");
        }
        BufferResource source = resources.buffer(binding.resource());
        source.requireContained(new ByteRange(binding.offset(), binding.length()));
        ByteBuffer sourceBytes = ByteBuffer.allocate(Math.toIntExact(binding.length())).order(ByteOrder.LITTLE_ENDIAN);
        assets.readKnown(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(binding.resource(), 0,
                binding.offset(), binding.length()), sourceBytes);
        sourceBytes.flip();
        int segmentCount = topology == PipelineState.PrimitiveTopology.DEBUG_LINE_STRIP
                ? draw.elementCount() - 1 : draw.elementCount() / 2;
        int sourceIndexBytes = draw.indexed()
                ? Objects.requireNonNull(draw.indexEncoding(), "indexed line draw lacks index encoding").bytes() : 0;
        ByteBuffer indexBytes = null;
        long indexContentVersion = 0L;
        if (draw.indexed()) {
            if (draw.indexBuffer() == null) throw new IllegalArgumentException("indexed line draw lacks index buffer");
            long indexOffset = Math.multiplyExact((long) draw.firstElement(), sourceIndexBytes);
            long indexLength = Math.multiplyExact((long) draw.elementCount(), sourceIndexBytes);
            resources.buffer(draw.indexBuffer()).requireContained(new ByteRange(indexOffset, indexLength));
            indexContentVersion = resources.contentVersion(draw.indexBuffer());
            if (indexContentVersion < 0L) throw new IllegalArgumentException("line index content was not captured");
            indexBytes = ByteBuffer.allocate(Math.toIntExact(indexLength)).order(ByteOrder.LITTLE_ENDIAN);
            assets.readKnown(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(draw.indexBuffer(), 0,
                    indexOffset, indexLength), indexBytes);
            indexBytes.flip();
        }
        int expandedVertices = Math.multiplyExact(segmentCount, 4);
        int expandedIndices = Math.multiplyExact(segmentCount, 6);
        ByteBuffer positions = ByteBuffer.allocate(Math.multiplyExact(expandedVertices, 3 * Float.BYTES))
                .order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer indices = ByteBuffer.allocate(Math.multiplyExact(expandedIndices, Integer.BYTES))
                .order(ByteOrder.LITTLE_ENDIAN);
        for (int segment = 0; segment < segmentCount; ++segment) {
            int logical0 = topology == PipelineState.PrimitiveTopology.DEBUG_LINE_STRIP ? segment : segment * 2;
            int logical1 = logical0 + 1;
            int vertexBaseOffset = draw.indexed() ? draw.baseVertex()
                    : Math.addExact(draw.baseVertex(), draw.firstElement());
            float[] first = linePosition(sourceBytes, binding.length(), layout.stride(), attribute.offset(),
                    vertexBaseOffset + lineIndex(indexBytes, logical0, draw.indexed(), sourceIndexBytes));
            float[] second = linePosition(sourceBytes, binding.length(), layout.stride(), attribute.offset(),
                    vertexBaseOffset + lineIndex(indexBytes, logical1, draw.indexed(), sourceIndexBytes));
            float[] side = lineSide(first, second);
            int vertexBase = segment * 4;
            putPosition(positions, first, side, 1.0f);
            putPosition(positions, first, side, -1.0f);
            putPosition(positions, second, side, 1.0f);
            putPosition(positions, second, side, -1.0f);
            indices.putInt(vertexBase).putInt(vertexBase + 1).putInt(vertexBase + 2)
                    .putInt(vertexBase + 2).putInt(vertexBase + 1).putInt(vertexBase + 3);
        }
        positions.flip();
        indices.flip();
        long seed = 0x4d435652_4c494e45L;
        seed = mix(seed, binding.resource().value());
        seed = mix(seed, vertexContentVersion);
        seed = mix(seed, draw.indexBuffer() == null ? 0L : draw.indexBuffer().value());
        seed = mix(seed, indexContentVersion);
        seed = mix(seed, draw.firstElement());
        seed = mix(seed, draw.elementCount());
        long vertexIdValue = (seed & Long.MAX_VALUE) | (1L << 62);
        long indexIdValue = (mix(seed, 0x9e3779b97f4a7c15L) & Long.MAX_VALUE) | (1L << 62);
        BufferResource generatedVertices = new BufferResource(new RenderResourceId(vertexIdValue),
                ResourceVersion.initial(), positions.remaining(), Set.of(BufferUsage.VERTEX, BufferUsage.STORAGE_READ,
                        BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT, BufferUsage.COPY_SOURCE, BufferUsage.COPY_DESTINATION));
        BufferResource generatedIndices = new BufferResource(new RenderResourceId(indexIdValue),
                ResourceVersion.initial(), indices.remaining(), Set.of(BufferUsage.INDEX,
                        BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT, BufferUsage.COPY_SOURCE, BufferUsage.COPY_DESTINATION));
        GeneratedResource generatedVertex = new GeneratedResource(generatedVertices,
                new ByteRange(0L, positions.remaining()), new ResourceData(positions), true);
        GeneratedResource generatedIndex = new GeneratedResource(generatedIndices,
                new ByteRange(0L, indices.remaining()), new ResourceData(indices), true);
        ResourceSlice.BufferSlice vertexSlice = new ResourceSlice.BufferSlice(generatedVertices,
                new ByteRange(0L, generatedVertices.byteSize()));
        ResourceSlice.BufferSlice indexSlice = new ResourceSlice.BufferSlice(generatedIndices,
                new ByteRange(0L, generatedIndices.byteSize()));
        AccelerationStructureTriangleGeometry geometry = new AccelerationStructureTriangleGeometry(vertexSlice,
                3 * Float.BYTES, expandedVertices, indexSlice, AccelerationStructureIndexFormat.UINT32,
                expandedIndices);
        long generatedVersion = mix(vertexContentVersion, indexContentVersion);
        GeometryKey key = new GeometryKey(new SemanticResourceId(vertexIdValue), generatedVersion, 0L,
                generatedVertices.byteSize(), new SemanticResourceId(indexIdValue), generatedVersion, 0L,
                generatedIndices.byteSize(), SemanticDrawState.IndexEncoding.UINT32, 3 * Float.BYTES,
                expandedVertices, expandedIndices, 0, position);
        return new MappedGeometry(key, geometry, new ShaderGeometry(vertexSlice, 0L),
                List.of(generatedVertex, generatedIndex));
    }

    private static int lineIndex(ByteBuffer indices, int logical, boolean indexed, int indexBytes) {
        if (!indexed) return logical;
        if (indexBytes == 2) return Short.toUnsignedInt(indices.getShort(logical * 2));
        return indices.getInt(logical * 4);
    }

    private static float[] linePosition(ByteBuffer bytes, long bindingLength, int stride,
            int attributeOffset, int vertexIndex) {
        if (vertexIndex < 0) throw new IllegalArgumentException("line vertex index is negative");
        long relative = Math.addExact(Math.multiplyExact((long) vertexIndex, stride), attributeOffset);
        if (relative < 0L || relative > bindingLength - 12L) {
            throw new IllegalArgumentException("line vertex index exceeds captured vertex range");
        }
        int offset = Math.toIntExact(relative);
        return new float[] {bytes.getFloat(offset), bytes.getFloat(offset + 4), bytes.getFloat(offset + 8)};
    }

    private static float[] lineSide(float[] first, float[] second) {
        float dx = second[0] - first[0], dy = second[1] - first[1], dz = second[2] - first[2];
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Float.isFinite(length) || length <= 1.0e-7f) throw new IllegalArgumentException("line segment is degenerate");
        float ax = Math.abs(dx) <= Math.abs(dy) && Math.abs(dx) <= Math.abs(dz) ? 1.0f : 0.0f;
        float ay = ax == 0.0f && Math.abs(dy) <= Math.abs(dz) ? 1.0f : 0.0f;
        float az = ax == 0.0f && ay == 0.0f ? 1.0f : 0.0f;
        float sx = dy * az - dz * ay, sy = dz * ax - dx * az, sz = dx * ay - dy * ax;
        float sideLength = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        float width = Math.max(1.0e-4f, length * 1.0e-4f) / sideLength;
        return new float[] {sx * width, sy * width, sz * width};
    }

    private static void putPosition(ByteBuffer output, float[] point, float[] side, float sign) {
        output.putFloat(point[0] + side[0] * sign).putFloat(point[1] + side[1] * sign)
                .putFloat(point[2] + side[2] * sign);
    }

    private static long mix(long value, long component) {
        return (value ^ component) * 0x100000001b3L;
    }

    /**
     * Publishes positions produced by an explicit shader-pack geometry resolver while retaining
     * the original captured index stream. The resolver owns the generated bytes and content
     * version; this mapper only validates the resulting generic triangle ABI.
     */
    public static MappedGeometry mapGeneratedVertices(RendererApiResourceTable resources,
            SemanticWorldFrame.Draw draw, PositionBinding position,
            SemanticResourceId generatedId, long generatedContentVersion,
            BufferResource generatedBuffer, ByteRange generatedRange, int vertexStride, int vertexCount,
            GeneratedResource generatedResource) {
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(draw, "draw");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(generatedId, "generatedId");
        Objects.requireNonNull(generatedBuffer, "generatedBuffer");
        Objects.requireNonNull(generatedRange, "generatedRange");
        Objects.requireNonNull(generatedResource, "generatedResource");
        if (!draw.indexed() || draw.indexEncoding() == null || draw.indexBuffer() == null
                || draw.instanceCount() != 1 || draw.firstInstance() != 0 || draw.baseVertex() != 0
                || draw.elementCount() < 3 || draw.elementCount() % 3 != 0
                || vertexStride < 12 || vertexCount < 3 || generatedContentVersion < 0L) {
            throw new IllegalArgumentException("generated vertex geometry does not describe one indexed triangle draw");
        }
        generatedBuffer.requireContained(generatedRange);
        if (generatedRange.lengthBytes() < Math.multiplyExact((long) vertexCount, vertexStride)) {
            throw new IllegalArgumentException("generated vertex range is smaller than its declared vertices");
        }
        int indexBytes = draw.indexEncoding().bytes();
        long indexOffset = Math.multiplyExact((long) draw.firstElement(), indexBytes);
        long indexLength = Math.multiplyExact((long) draw.elementCount(), indexBytes);
        BufferResource indexBuffer = resources.buffer(draw.indexBuffer());
        ByteRange indexRange = new ByteRange(indexOffset, indexLength);
        indexBuffer.requireContained(indexRange);
        long indexVersion = resources.contentVersion(draw.indexBuffer());
        if (indexVersion < 0L) throw new IllegalArgumentException("generated geometry index content was not captured");
        ResourceSlice.BufferSlice vertices = new ResourceSlice.BufferSlice(generatedBuffer, generatedRange);
        ResourceSlice.BufferSlice indices = new ResourceSlice.BufferSlice(indexBuffer, indexRange);
        AccelerationStructureIndexFormat apiIndexFormat = draw.indexEncoding() == SemanticDrawState.IndexEncoding.UINT16
                ? AccelerationStructureIndexFormat.UINT16 : AccelerationStructureIndexFormat.UINT32;
        AccelerationStructureTriangleGeometry geometry = new AccelerationStructureTriangleGeometry(vertices,
                vertexStride, vertexCount, indices, apiIndexFormat, draw.elementCount());
        GeometryKey key = new GeometryKey(generatedId, generatedContentVersion, generatedRange.offsetBytes(),
                generatedRange.lengthBytes(), draw.indexBuffer(), indexVersion, indexOffset, indexLength,
                draw.indexEncoding(), vertexStride, vertexCount, draw.elementCount(), 0, position);
        return new MappedGeometry(key, geometry, new ShaderGeometry(vertices, 0L), List.of(generatedResource));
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
