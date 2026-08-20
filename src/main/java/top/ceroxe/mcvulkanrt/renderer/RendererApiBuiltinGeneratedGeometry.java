package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongPredicate;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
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
    private int slot;
    private long sequence = -1L;
    private long nextVertexOffset;
    private boolean used;

    RendererApiBuiltinGeneratedGeometry(LongPredicate sequenceComplete) {
        this.sequenceComplete = sequenceComplete;
    }

    RendererApiBuiltinGeneratedGeometry() {
        this(ignored -> true);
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
    }

    @Override
    public synchronized Optional<RayTracingGeometryMapper.MappedGeometry> resolve(RtCaptureCoordinator.CapturedDraw draw,
            RendererApiRtShaderProvider.ResolvedPipeline pipeline, RendererApiResourceTable resources,
            OwnedSemanticAssets assets, int drawIndex) {
        if (sequence < 0L) throw new IllegalStateException("shader-generated geometry has no active frame");
        if (!draw.vertexBuffers().isEmpty()) return Optional.empty();
        String source = draw.pipeline().shaders().vertexSource().orElse("");
        if (!source.contains("CloudFaces") || !source.contains("CloudInfo")
                || !source.contains("gl_VertexID")) {
            return Optional.empty();
        }
        RtCaptureCoordinator.UniformBinding faces = requireUniform(draw, "CloudFaces");
        RtCaptureCoordinator.UniformBinding info = requireUniform(draw, "CloudInfo");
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
        SemanticContentSlice faceSlice = new SemanticContentSlice(faces.resource(), 0, faces.offset(), faceBytes);
        SemanticContentSlice infoSlice = new SemanticContentSlice(info.resource(), 0, info.offset(), 44L);
        if (!assets.hasKnownContent(faceSlice) || !assets.hasKnownContent(infoSlice)) {
            throw new IllegalArgumentException("shader-generated geometry bytes are not owned");
        }
        ByteBuffer faceData = ByteBuffer.allocate(Math.toIntExact(faceBytes)).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer infoData = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        assets.readKnown(faceSlice, faceData);
        assets.readKnown(infoSlice, infoData);
        faceData.flip();
        infoData.flip();

        float offsetX = infoData.getFloat(16);
        float offsetY = infoData.getFloat(20);
        float offsetZ = infoData.getFloat(24);
        float sizeX = infoData.getFloat(32);
        float sizeY = infoData.getFloat(36);
        float sizeZ = infoData.getFloat(40);
        requireFinite(offsetX, offsetY, offsetZ, sizeX, sizeY, sizeZ);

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
        ByteBuffer vertices = ByteBuffer.allocate(activeBytes).order(ByteOrder.LITTLE_ENDIAN);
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
        long contentVersion = fingerprint(resources.contentVersion(faces.resource()),
                resources.contentVersion(info.resource()), draw.elementCount(), offsetX, offsetY, offsetZ);
        ByteRange activeRange = new ByteRange(vertexOffset, activeBytes);
        RayTracingGeometryMapper.GeneratedResource generated = new RayTracingGeometryMapper.GeneratedResource(
                buffer, activeRange, new ResourceData(vertices), true);
        return Optional.of(RayTracingGeometryMapper.mapGeneratedVertices(resources, draw,
                pipeline.positionBinding(), new SemanticResourceId(GENERATED_VERTEX_ID), contentVersion,
                buffer, activeRange, POSITION_BYTES, vertexCount, generated));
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

    private static RtCaptureCoordinator.UniformBinding requireUniform(RtCaptureCoordinator.CapturedDraw draw,
            String name) {
        List<RtCaptureCoordinator.UniformBinding> matches = draw.uniforms().stream()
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

    private static void requireFinite(float... values) {
        for (float value : values) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException("shader-generated geometry contains non-finite input");
        }
    }
}
