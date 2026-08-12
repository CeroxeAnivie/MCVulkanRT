package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.mixin.StagedVertexBufferDrawAccessor;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.particle.SingleQuadParticle;

/** Render-thread capture of final vanilla-prepared world triangles. */
public final class RtPreparedGeometryCapture {
    private static final int MAX_DRAWS = 4_096;
    private static final long MAX_FRAME_BYTES = 64L << 20;
    private static final int MAX_DRAW_BYTES = 16 << 20;

    private static final IdentityHashMap<StagedVertexBuffer.Draw, MaterialFacts> MATERIALS =
            new IdentityHashMap<>();
    /**
     * A StagedVertexBuffer can be uploaded more than once while one vanilla world frame is being
     * prepared.  Its draw list is retained by the buffer, so observing the same Draw twice would
     * copy and compile identical final triangles twice.  The capture contract is one immutable
     * sample per frame; identity is the only stable key here because Draw has no content id.
     */
    private static final IdentityHashMap<StagedVertexBuffer.Draw, Boolean> UPLOADED_DRAWS =
            new IdentityHashMap<>();
    private static final ArrayList<RtPreparedGeometryDraw> CAPTURED = new ArrayList<>();
    private static long ownerThreadId;
    private static long frameSequence;
    private static long resourceGeneration;
    private static double cameraX;
    private static double cameraY;
    private static double cameraZ;
    private static long retainedBytes;
    private static long uploadedDraws;
    private static long nonEmptyDraws;
    private static long associatedDraws;
    private static long capturedDraws;
    private static long unassociatedDraws;
    private static long unsupportedTopologies;
    private static String firstUnassociatedFormat = "none";
    private static int skippedNonTriangles;
    private static boolean open;
    private static boolean invalid;
    private static String failure = "none";

    private RtPreparedGeometryCapture() {
    }

    public static void beginFrame(double x, double y, double z) {
        requireRenderThread();
        abortFrame();
        UPLOADED_DRAWS.clear();
        frameSequence = frameSequence == Long.MAX_VALUE ? 1L : frameSequence + 1L;
        if (!RtPreparedGeometryRuntime.tryClaimCapture()) return;
        open = true;
        invalid = false;
        failure = "none";
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            fail("camera position is not finite");
            return;
        }
        long generation = RtCaptureFirstResourceGeneration.current();
        if (generation <= 0L) {
            fail("resource generation is not ready");
            return;
        }
        resourceGeneration = generation;
        cameraX = x;
        cameraY = y;
        cameraZ = z;
    }

    public static void associate(StagedVertexBuffer.Draw draw, RenderType renderType) {
        if (!open || invalid || draw == null || renderType == null) return;
        requireRenderThread();
        try {
            RtPreparedMaterialDefinition definition =
                    RtPreparedMaterialCapture.capture(renderType, resourceGeneration);
            Matrix4f transform = RtPreparedMaterialCapture.textureTransform(renderType);
            MATERIALS.put(draw, new MaterialFacts(
                    definition, transform == null ? null : transform.get(new float[16]),
                    RtPreparedGeometrySourceContext.current()));
        } catch (RuntimeException captureFailure) {
            fail(detail(captureFailure));
        }
    }

    public static void associateParticle(
            StagedVertexBuffer.Draw draw,
            SingleQuadParticle.Layer layer
    ) {
        if (!open || invalid || draw == null || layer == null) return;
        requireRenderThread();
        try {
            RtPreparedMaterialDefinition definition = RtPreparedMaterialCapture.captureParticle(
                    layer.textureAtlasLocation(), layer.translucent(), resourceGeneration);
            MATERIALS.put(draw, new MaterialFacts(
                    definition, null, RtMinecraftContentSource.PARTICLE));
        } catch (RuntimeException captureFailure) {
            fail(detail(captureFailure));
        }
    }

    public static void captureUploadedDraws(List<StagedVertexBuffer.Draw> draws) {
        if (!open || invalid || draws == null) return;
        requireRenderThread();
        try {
            for (StagedVertexBuffer.Draw draw : draws) {
                if (draw == null) continue;
                if (UPLOADED_DRAWS.put(draw, Boolean.TRUE) != null) continue;
                uploadedDraws++;
                StagedVertexBufferDrawAccessor access = (StagedVertexBufferDrawAccessor) draw;
                int vertexCount = access.mcvulkanrt$vertexCount();
                if (vertexCount <= 0) continue;
                nonEmptyDraws++;
                MaterialFacts material = MATERIALS.get(draw);
                RtMinecraftContentSourceLedger.markUploaded(
                        material == null ? RtMinecraftContentSource.UNKNOWN : material.source);
                if (material == null) {
                    unassociatedDraws++;
                    RtMinecraftContentSourceLedger.markUnassociated(
                            RtPreparedGeometrySourceContext.current());
                    if ("none".equals(firstUnassociatedFormat)) {
                        VertexFormat unknown = access.mcvulkanrt$format();
                        firstUnassociatedFormat = unknown == null ? "null" : unknown.toString();
                    }
                    continue;
                }
                associatedDraws++;
                PrimitiveTopology topology = access.mcvulkanrt$primitiveTopology();
                if (!RtPreparedGeometryTopology.triangular(topology)) {
                    skippedNonTriangles++;
                    unsupportedTopologies++;
                    RtMinecraftContentSourceLedger.markUnsupported(material.source);
                    continue;
                }
                VertexFormat format = access.mcvulkanrt$format();
                RtVertexLayout layout = layout(format);
                int byteCount = Math.multiplyExact(vertexCount, layout.stride());
                if (byteCount > MAX_DRAW_BYTES || retainedBytes > MAX_FRAME_BYTES - byteCount) {
                    throw new IllegalArgumentException("prepared geometry byte bound exceeded");
                }
                byte[] vertices = copyVertices(access.mcvulkanrt$vertexBufferSlices(), byteCount);
                int[] indices = RtPreparedGeometryTopology.triangleIndices(topology, vertexCount);
                if (indices.length == 0) continue;
                long drawBytes = (long) vertices.length + (long) indices.length * Integer.BYTES
                        + (material.textureTransform == null ? 0L : 16L * Float.BYTES);
                if (CAPTURED.size() == MAX_DRAWS || retainedBytes > MAX_FRAME_BYTES - drawBytes) {
                    throw new IllegalArgumentException("prepared geometry frame bound exceeded");
                }
                // Both arrays were allocated exclusively for this detached draw. Transfer them
                // directly so the render thread does not immediately duplicate every captured
                // vertex and index byte before handing the immutable frame to its worker.
                CAPTURED.add(RtPreparedGeometryDraw.takeOwnership(
                        layout, vertices, indices, material.definition, material.textureTransform));
                capturedDraws++;
                RtMinecraftContentSourceLedger.markCaptured(material.source);
                retainedBytes += drawBytes;
            }
        } catch (RuntimeException captureFailure) {
            fail(detail(captureFailure));
        }
    }

    public static void finishFrame() {
        if (!open) return;
        requireRenderThread();
        if (!invalid) {
            RtPreparedGeometryRuntime.submit(new RtPreparedGeometryFrame(
                    frameSequence, resourceGeneration, cameraX, cameraY, cameraZ,
                    List.copyOf(CAPTURED), skippedNonTriangles, retainedBytes));
        } else {
            RtPreparedGeometryRuntime.rejectCapture(frameSequence, failure);
        }
        clearFrame();
    }

    public static void abortFrame() {
        if (!open && MATERIALS.isEmpty() && CAPTURED.isEmpty()) return;
        boolean abandonedDemand = open;
        clearFrame();
        if (abandonedDemand) RtPreparedGeometryRuntime.requestCapture();
    }

    private static void clearFrame() {
        MATERIALS.clear();
        UPLOADED_DRAWS.clear();
        CAPTURED.clear();
        retainedBytes = 0L;
        skippedNonTriangles = 0;
        open = false;
        invalid = false;
        failure = "none";
    }

    private static void fail(String detail) {
        invalid = true;
        failure = detail == null || detail.isBlank() ? "unknown capture failure" : detail;
    }

    private static RtVertexLayout layout(VertexFormat format) {
        if (format == null || format.getStepRate() != 0
                || !matches(format, "Position", GpuFormat.RGB32_FLOAT)) {
            throw new IllegalArgumentException("prepared draw has an unsupported vertex format");
        }
        requireOptional(format, "UV0", GpuFormat.RG32_FLOAT);
        requireOptional(format, "Color", GpuFormat.RGBA8_UNORM);
        requireOptional(format, "UV2", GpuFormat.RG16_SINT);
        requireOptional(format, "Normal", GpuFormat.RGBA8_SNORM);
        return new RtVertexLayout(
                format.getVertexSize(), offset(format, "Position"), offset(format, "UV0"),
                offset(format, "Color"), offset(format, "UV2"), offset(format, "Normal"));
    }

    private static byte[] copyVertices(List<ByteBufferBuilder.Result> slices, int expectedBytes) {
        byte[] output = new byte[expectedBytes];
        int cursor = 0;
        for (ByteBufferBuilder.Result result : slices) {
            ByteBuffer source = result.byteBuffer().duplicate();
            int remaining = source.remaining();
            if (remaining > output.length - cursor) {
                throw new IllegalArgumentException("prepared draw slices exceed declared vertex bytes");
            }
            source.get(output, cursor, remaining);
            cursor += remaining;
        }
        if (cursor != output.length) {
            throw new IllegalArgumentException("prepared draw slices do not cover declared vertices");
        }
        return output;
    }

    private static int offset(VertexFormat format, String name) {
        VertexFormatElement element = format.getElement(name);
        return element == null ? -1 : element.offset();
    }

    private static boolean matches(VertexFormat format, String name, GpuFormat expected) {
        VertexFormatElement element = format.getElement(name);
        return element != null && element.format() == expected;
    }

    private static void requireOptional(VertexFormat format, String name, GpuFormat expected) {
        VertexFormatElement element = format.getElement(name);
        if (element != null && element.format() != expected) {
            throw new IllegalArgumentException("prepared draw attribute " + name + " has wrong format");
        }
    }

    private static void requireRenderThread() {
        long current = Thread.currentThread().threadId();
        if (ownerThreadId == 0L) ownerThreadId = current;
        if (ownerThreadId != current) {
            throw new IllegalStateException("prepared geometry capture crossed render threads");
        }
    }

    private static String detail(Throwable failure) {
        return failure.getMessage() == null || failure.getMessage().isBlank()
                ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    private record MaterialFacts(
            RtPreparedMaterialDefinition definition,
            float[] textureTransform,
            RtMinecraftContentSource source
    ) { }

    public static synchronized Diagnostics diagnostics() {
        return new Diagnostics(uploadedDraws, nonEmptyDraws, associatedDraws, capturedDraws,
                unassociatedDraws, unsupportedTopologies, firstUnassociatedFormat);
    }

    public record Diagnostics(long uploaded, long nonEmpty, long associated, long captured,
                              long unassociated, long unsupportedTopology,
                              String firstUnassociatedFormat) { }
}
