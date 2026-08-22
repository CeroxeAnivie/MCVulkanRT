package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongPredicate;
import java.util.OptionalLong;
import top.ceroxe.mcvulkanrt.semantic.SemanticAssetView;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/**
 * Explicit geometry implementation for captured pipelines whose vertex stage is driven entirely
 * by uniform/texel-buffer inputs. The resolver is admitted by retained shader evidence and exact
 * binding names, never by a Minecraft object category or world query.
 */
final class RendererApiBuiltinGeneratedGeometry implements RendererApiRtFrameAssembler.GeometryResolver {
    private static final int MAXIMUM_FACE_RECORDS = 262_144;
    // CloudRenderer.encodeFace writes one R8_SINT texel for each of the three
    // values below. Treating this texel buffer as three native integers would
    // combine four faces and corrupt direction/flag decoding.
    private static final int FACE_RECORD_BYTES = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int POSITION_BYTES = 12;
    private static final long GENERATED_VERTEX_ID = Long.MAX_VALUE - 5_000_000L;
    static final Set<BufferUsage> GENERATED_VERTEX_USAGES = Set.of(
            BufferUsage.VERTEX,
            BufferUsage.STORAGE_READ,
            BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT,
            BufferUsage.COPY_SOURCE,
            BufferUsage.COPY_DESTINATION);
    private static final float[] FACE_VERTICES = {
            1, 0, 0,  1, 0, 1,  0, 0, 1,  0, 0, 0,
            0, 1, 0,  0, 1, 1,  1, 1, 1,  1, 1, 0,
            0, 0, 0,  0, 1, 0,  1, 1, 0,  1, 0, 0,
            1, 0, 1,  1, 1, 1,  0, 1, 1,  0, 0, 1,
            0, 0, 1,  0, 1, 1,  0, 1, 0,  0, 0, 0,
            1, 0, 0,  1, 1, 0,  1, 1, 1,  1, 0, 1
    };

    private final LongPredicate sequenceComplete;
    private final BufferResource[] vertexBuffers = new BufferResource[3];
    private final long[] lastSequences = {-1L, -1L, -1L};
    @SuppressWarnings("unchecked")
    private final Map<Integer, GeneratedEntry>[] acceptedEntries = (Map<Integer, GeneratedEntry>[]) new Map<?, ?>[3];
    private final Map<Integer, GeneratedEntry> pendingEntries = new HashMap<>();
    private ByteBuffer faceScratch;
    private final ByteBuffer infoScratch = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
    private ByteBuffer vertexScratch;
    private int slot;
    private long sequence = -1L;
    private long nextVertexOffset;
    private boolean used;

    RendererApiBuiltinGeneratedGeometry(LongPredicate sequenceComplete) {
        this.sequenceComplete = sequenceComplete;
        for (int index = 0; index < acceptedEntries.length; ++index) acceptedEntries[index] = Map.of();
    }

    RendererApiBuiltinGeneratedGeometry() {
        this(ignored -> true);
    }

    @Override
    public synchronized OptionalLong cacheSignature(SemanticWorldFrame.Draw draw,
            RendererApiRtShaderProvider.ResolvedPipeline pipeline, RendererApiResourceTable resources) {
        if (!draw.vertexBuffers().isEmpty()) return OptionalLong.empty();
        String source = draw.pipeline().shaders().vertexSource().orElse("");
        if (!source.contains("CloudFaces") || !source.contains("CloudInfo")
                || !source.contains("gl_VertexID")) return OptionalLong.empty();
        SemanticWorldFrame.UniformBinding faces = requireUniform(draw, "CloudFaces");
        SemanticWorldFrame.UniformBinding info = requireUniform(draw, "CloudInfo");
        if (!draw.indexed() || draw.elementCount() % 6 != 0 || draw.firstElement() != 0
                || draw.baseVertex() != 0) return OptionalLong.empty();
        long value = 0xcbf29ce484222325L;
        value = mix(value, faces.resource().value());
        value = mix(value, resources.contentVersion(faces.resource()));
        value = mix(value, faces.offset());
        value = mix(value, faces.length());
        value = mix(value, info.resource().value());
        value = mix(value, resources.contentVersion(info.resource()));
        value = mix(value, info.offset());
        value = mix(value, info.length());
        value = mix(value, draw.indexBuffer() == null ? 0L : draw.indexBuffer().value());
        value = mix(value, draw.elementCount());
        return OptionalLong.of(value);
    }

    @Override
    public synchronized void beginFrame(long sequence) {
        if (sequence < 0L) throw new IllegalArgumentException("geometry frame sequence must not be negative");
        if (this.sequence >= 0L) {
            throw new IllegalStateException("shader-generated geometry frame has no outcome: " + this.sequence);
        }
        this.sequence = sequence;
        slot = Math.toIntExact(sequence % vertexBuffers.length);
        nextVertexOffset = 0L;
        used = false;
        pendingEntries.clear();
    }

    @Override
    public synchronized Optional<RayTracingGeometryMapper.MappedGeometry> resolve(SemanticWorldFrame.Draw draw,
            RendererApiRtShaderProvider.ResolvedPipeline pipeline, RendererApiResourceTable resources,
            SemanticAssetView assets, int drawIndex) {
        if (sequence < 0L) throw new IllegalStateException("shader-generated geometry has no active frame");
        if (!draw.vertexBuffers().isEmpty()) return Optional.empty();
        String source = draw.pipeline().shaders().vertexSource().orElse("");
        if (!source.contains("CloudFaces") || !source.contains("CloudInfo")
                || !source.contains("gl_VertexID")) {
            return Optional.empty();
        }
        SemanticWorldFrame.UniformBinding faces = requireUniform(draw, "CloudFaces");
        SemanticWorldFrame.UniformBinding info = requireUniform(draw, "CloudInfo");
        if (!draw.indexed() || draw.elementCount() % 6 != 0 || draw.firstElement() != 0
                || draw.baseVertex() != 0) {
            throw new IllegalArgumentException("shader-generated quad stream is not exactly indexed from zero");
        }
        int faceCount = draw.elementCount() / 6;
        if (faceCount <= 0 || faceCount > MAXIMUM_FACE_RECORDS) {
            throw new IllegalArgumentException("shader-generated face count exceeds the bounded geometry ABI");
        }
        long faceBytes = Math.multiplyExact((long) faceCount, FACE_RECORD_BYTES);
        if (faceBytes > faces.length() || info.length() < 44L) {
            throw new IllegalArgumentException("shader-generated geometry inputs are truncated");
        }
        int vertexCount = Math.multiplyExact(faceCount, VERTICES_PER_FACE);
        int activeBytes = Math.multiplyExact(vertexCount, POSITION_BYTES);
        BufferResource buffer = ensureVertexBuffer(slot);
        if (!used) {
            long previous = lastSequences[slot];
            if (previous >= 0L && !sequenceComplete.test(previous)) {
                throw new IllegalStateException("shader-generated vertex ring slot remains in flight: " + previous);
            }
            used = true;
        }
        long vertexOffset = nextVertexOffset;
        nextVertexOffset = Math.addExact(nextVertexOffset, activeBytes);
        if (nextVertexOffset > buffer.byteSize()) {
            throw new IllegalArgumentException("shader-generated vertices exceed the bounded provider buffer");
        }
        long facesVersion = resources.contentVersion(faces.resource());
        long infoVersion = resources.contentVersion(info.resource());
        long indexVersion = resources.contentVersion(draw.indexBuffer());
        if (facesVersion < 0L || infoVersion < 0L || indexVersion < 0L) {
            throw new IllegalArgumentException("shader-generated geometry has unknown source versions");
        }
        GeneratedSignature signature = new GeneratedSignature(drawIndex, faces.resource(), faces.offset(), faceBytes,
                facesVersion, info.resource(), info.offset(), infoVersion, draw.indexBuffer(), indexVersion,
                draw.firstElement(), draw.elementCount(), draw.indexEncoding(), vertexOffset, activeBytes,
                pipeline.positionBinding());
        GeneratedEntry cached = acceptedEntries[slot].get(drawIndex);
        if (cached != null && cached.signature().equals(signature)) {
            pendingEntries.put(drawIndex, cached);
            return Optional.of(withUpdateEveryFrame(cached.geometry(), false));
        }

        SemanticContentSlice faceSlice = new SemanticContentSlice(faces.resource(), 0, faces.offset(), faceBytes);
        SemanticContentSlice infoSlice = new SemanticContentSlice(info.resource(), 0, info.offset(), 44L);
        ByteBuffer faceData = ensureScratch(faceScratch, Math.toIntExact(faceBytes));
        faceScratch = faceData;
        faceData.clear();
        infoScratch.clear();
        try {
            assets.readKnown(faceSlice, faceData);
            assets.readKnown(infoSlice, infoScratch);
        } catch (IllegalStateException failure) {
            throw new IllegalArgumentException("shader-generated geometry bytes are not owned", failure);
        }
        faceData.flip();
        infoScratch.flip();

        float offsetX = infoScratch.getFloat(16);
        float offsetY = infoScratch.getFloat(20);
        float offsetZ = infoScratch.getFloat(24);
        float sizeX = infoScratch.getFloat(32);
        float sizeY = infoScratch.getFloat(36);
        float sizeZ = infoScratch.getFloat(40);
        requireFinite(offsetX, offsetY, offsetZ, sizeX, sizeY, sizeZ);

        ByteBuffer vertices = ensureScratch(vertexScratch, activeBytes);
        vertexScratch = vertices;
        vertices.clear().order(ByteOrder.LITTLE_ENDIAN);
        for (int face = 0; face < faceCount; ++face) {
            FaceRecord record = decodeFace(faceData);
            int cellX = record.cellX();
            int cellZ = record.cellZ();
            int flags = record.flags();
            int direction = flags & 7;
            if (direction < 0 || direction >= 6) {
                throw new IllegalArgumentException("shader-generated face direction is outside its vertex table");
            }
            boolean inside = (flags & (1 << 4)) != 0;
            cellX = (cellX << 1) | ((flags >>> 7) & 1);
            cellZ = (cellZ << 1) | ((flags >>> 6) & 1);
            for (int vertex = 0; vertex < VERTICES_PER_FACE; ++vertex) {
                int quadVertex = inside ? 3 - vertex : vertex;
                int base = (direction * VERTICES_PER_FACE + quadVertex) * 3;
                vertices.putFloat((FACE_VERTICES[base] + cellX) * sizeX + offsetX);
                vertices.putFloat(FACE_VERTICES[base + 1] * sizeY + offsetY);
                vertices.putFloat((FACE_VERTICES[base + 2] + cellZ) * sizeZ + offsetZ);
            }
        }
        vertices.flip();
        long contentVersion = fingerprint(facesVersion, infoVersion, draw.elementCount(), offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ);
        ByteRange activeRange = new ByteRange(vertexOffset, activeBytes);
        RayTracingGeometryMapper.GeneratedResource generated = new RayTracingGeometryMapper.GeneratedResource(
                buffer, activeRange, new ResourceData(vertices), true);
        RayTracingGeometryMapper.MappedGeometry mapped = RayTracingGeometryMapper.mapGeneratedVertices(resources, draw,
                pipeline.positionBinding(), new SemanticResourceId(GENERATED_VERTEX_ID), contentVersion,
                buffer, activeRange, POSITION_BYTES, vertexCount, generated);
        GeneratedEntry entry = new GeneratedEntry(signature, mapped);
        pendingEntries.put(drawIndex, entry);
        return Optional.of(mapped);
    }

    /** Decodes the exact three-byte record emitted by CloudRenderer.encodeFace. */
    static FaceRecord decodeFace(ByteBuffer data) {
        if (data.remaining() < FACE_RECORD_BYTES) {
            throw new IllegalArgumentException("shader-generated face record is truncated");
        }
        return new FaceRecord(data.get(), data.get(), data.get() & 0xff);
    }

    record FaceRecord(int cellX, int cellZ, int flags) {
        FaceRecord {
            if (flags < 0 || flags > 0xff) throw new IllegalArgumentException("face flags exceed R8 range");
        }
    }

    @Override
    public synchronized void onFrameAccepted(long acceptedSequence) {
        requireActive(acceptedSequence);
        if (used) lastSequences[slot] = acceptedSequence;
        acceptedEntries[slot] = Map.copyOf(pendingEntries);
        clearFrame();
    }

    @Override
    public synchronized void onFrameRejected(long rejectedSequence) {
        requireActive(rejectedSequence);
        clearFrame();
    }

    private void requireActive(long expectedSequence) {
        if (sequence != expectedSequence) {
            throw new IllegalStateException("shader-generated geometry outcome does not match its active frame");
        }
    }

    private void clearFrame() {
        sequence = -1L;
        nextVertexOffset = 0L;
        used = false;
        pendingEntries.clear();
    }

    private BufferResource ensureVertexBuffer(int index) {
        if (vertexBuffers[index] == null) {
            long capacity = Math.multiplyExact(Math.multiplyExact((long) MAXIMUM_FACE_RECORDS,
                    VERTICES_PER_FACE), POSITION_BYTES);
            long id = GENERATED_VERTEX_ID - index;
            vertexBuffers[index] = new BufferResource(new RenderResourceId(id), ResourceVersion.initial(),
                    capacity, GENERATED_VERTEX_USAGES);
        }
        return vertexBuffers[index];
    }

    private static SemanticWorldFrame.UniformBinding requireUniform(SemanticWorldFrame.Draw draw,
            String name) {
        List<SemanticWorldFrame.UniformBinding> matches = draw.uniforms().stream()
                .filter(binding -> binding.name().equals(name)).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("shader-generated geometry requires exactly one " + name + " binding");
        }
        return matches.getFirst();
    }

    private static long fingerprint(long facesVersion, long infoVersion, int elements, float... values) {
        if (facesVersion < 0L || infoVersion < 0L) {
            throw new IllegalArgumentException("shader-generated geometry has unknown source versions");
        }
        long value = 0xcbf29ce484222325L;
        value = (value ^ facesVersion) * 0x100000001b3L;
        value = (value ^ infoVersion) * 0x100000001b3L;
        value = (value ^ elements) * 0x100000001b3L;
        for (float component : values) value = (value ^ Float.floatToRawIntBits(component)) * 0x100000001b3L;
        return value & Long.MAX_VALUE;
    }

    private static ByteBuffer ensureScratch(ByteBuffer existing, int required) {
        if (existing != null && existing.capacity() >= required) return existing;
        int capacity = existing == null ? 256 : existing.capacity();
        while (capacity < required) {
            int next = capacity << 1;
            if (next <= capacity) return ByteBuffer.allocate(required).order(ByteOrder.LITTLE_ENDIAN);
            capacity = next;
        }
        return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static RayTracingGeometryMapper.MappedGeometry withUpdateEveryFrame(
            RayTracingGeometryMapper.MappedGeometry geometry, boolean updateEveryFrame) {
        RayTracingGeometryMapper.GeneratedResource source = geometry.generatedResources().getFirst();
        if (source.updateEveryFrame() == updateEveryFrame) return geometry;
        RayTracingGeometryMapper.GeneratedResource adjusted = new RayTracingGeometryMapper.GeneratedResource(
                source.resource(), source.destination(), source.data(), updateEveryFrame);
        return new RayTracingGeometryMapper.MappedGeometry(geometry.key(), geometry.geometry(),
                geometry.shaderGeometry(), List.of(adjusted));
    }

    private record GeneratedSignature(int drawIndex, SemanticResourceId facesResource, long facesOffset,
            long faceBytes, long facesVersion, SemanticResourceId infoResource, long infoOffset, long infoVersion,
            SemanticResourceId indexResource, long indexVersion, int firstElement, int elementCount,
            top.ceroxe.mcvulkanrt.semantic.SemanticDrawState.IndexEncoding indexEncoding, long vertexOffset,
            int activeBytes, RayTracingGeometryMapper.PositionBinding position) {
    }

    private record GeneratedEntry(GeneratedSignature signature, RayTracingGeometryMapper.MappedGeometry geometry) {
        private GeneratedEntry {
            signature = java.util.Objects.requireNonNull(signature, "signature");
            geometry = java.util.Objects.requireNonNull(geometry, "geometry");
        }
    }

    private static void requireFinite(float... values) {
        for (float value : values) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException("shader-generated geometry contains non-finite input");
        }
    }

    private static long mix(long value, long component) {
        return (value ^ component) * 0x100000001b3L;
    }
}
