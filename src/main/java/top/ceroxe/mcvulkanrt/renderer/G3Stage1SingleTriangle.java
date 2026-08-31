package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDimension;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;

/**
 * G3 stage 1 package-only projection.  The input is an owned immutable byte view; no Minecraft
 * object, command encoder, or window pixel is reachable from this type.  This is intentionally
 * limited to one non-indexed triangle until the real package projection has passed this gate.
 */
public final class G3Stage1SingleTriangle {
    public static final int VERTEX_STRIDE_BYTES = 12;
    public static final int VERTEX_COUNT = 3;
    public static final int VERTEX_BYTES = VERTEX_STRIDE_BYTES * VERTEX_COUNT;

    private G3Stage1SingleTriangle() {
    }

    public static Input input(long packageId, long packageDigest, ByteBuffer ownedVertices,
            int width, int height) {
        Objects.requireNonNull(ownedVertices, "ownedVertices");
        if (packageId <= 0L || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("invalid stage 1 package metadata");
        }
        ByteBuffer source = ownedVertices.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer bytes = ByteBuffer.allocate(source.remaining()).order(ByteOrder.LITTLE_ENDIAN);
        bytes.put(source).flip();
        bytes = bytes.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.remaining() != VERTEX_BYTES) {
            throw new IllegalArgumentException("stage 1 requires exactly three float3 vertices");
        }
        return new Input(packageId, packageDigest, bytes, width, height);
    }

    /** Projects one complete package into explicit API resources and AS commands. */
    public static Scene project(Input input) {
        Objects.requireNonNull(input, "input");
        if (!input.complete()) throw new IllegalArgumentException("stage 1 package is incomplete");
        ByteBuffer bytes = input.vertices().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < VERTEX_COUNT * 3; i++) {
            if (!Float.isFinite(bytes.getFloat())) {
                throw new IllegalArgumentException("stage 1 vertex contains a non-finite value");
            }
        }
        long content = input.contentIdentity();
        long version = content & Long.MAX_VALUE;
        if (version == 0L) version = 1L;
        BufferResource vertices = new BufferResource(new RenderResourceId(resourceId(0x5301_0000_0000_0000L, content)),
                new ResourceVersion(version), VERTEX_BYTES,
                Set.of(BufferUsage.VERTEX, BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT));
        ResourceSlice.BufferSlice vertexSlice = new ResourceSlice.BufferSlice(vertices,
                new ByteRange(0L, VERTEX_BYTES));
        AccelerationStructureTriangleGeometry geometry = new AccelerationStructureTriangleGeometry(
                vertexSlice, VERTEX_STRIDE_BYTES, VERTEX_COUNT, null, null, 0);
        AccelerationStructureResource blas = new AccelerationStructureResource(
                new RenderResourceId(resourceId(0x5302_0000_0000_0000L, content)), ResourceVersion.initial(),
                top.ceroxe.rt.renderer.api.AccelerationStructureKind.BOTTOM_LEVEL, false);
        BuildBottomLevelAccelerationStructureCommand blasBuild =
                new BuildBottomLevelAccelerationStructureCommand(blas, AccelerationStructureBuildMode.BUILD,
                        List.of(geometry));
        AccelerationStructureInstance instance = new AccelerationStructureInstance(
                blas, AffineTransform3x4.identity(), 0, 0xff, 0, false, false);
        AccelerationStructureResource tlas = new AccelerationStructureResource(
                new RenderResourceId(0x5303_0000L), ResourceVersion.initial(),
                top.ceroxe.rt.renderer.api.AccelerationStructureKind.TOP_LEVEL, true);
        BuildTopLevelAccelerationStructureCommand tlasBuild =
                new BuildTopLevelAccelerationStructureCommand(tlas, AccelerationStructureBuildMode.BUILD,
                        List.of(instance));
        TextureResource outputTexture = new TextureResource(new RenderResourceId(0x5304_0000L),
                new ResourceVersion(input.packageId()), TextureDimension.TEXTURE_2D,
                input.width(), input.height(), 1, 1, 1, 1, TextureFormat.RGBA8_UNORM,
                Set.of(TextureUsage.STORAGE_READ_WRITE, TextureUsage.COPY_SOURCE));
        TextureView output = new TextureView(outputTexture, TextureViewDimension.TEXTURE_2D,
                new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1));
        return new Scene(input, content, vertices, geometry, blas, blasBuild, instance, tlas, tlasBuild, output);
    }

    private static long resourceId(long namespace, long identity) {
        long mixed = identity ^ Long.rotateLeft(identity, 29) ^ (identity >>> 17);
        return namespace | (mixed & 0x0000_ffff_ffff_ffffL);
    }

    public record Input(long packageId, long packageDigest, ByteBuffer vertices, int width, int height) {
        public Input {
            if (packageId <= 0L || width <= 0 || height <= 0) throw new IllegalArgumentException("invalid input");
            vertices = Objects.requireNonNull(vertices, "vertices").asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
            if (vertices.remaining() != VERTEX_BYTES) throw new IllegalArgumentException("invalid vertex bytes");
        }

        public boolean complete() {
            return packageId > 0L && width > 0 && height > 0 && vertices.isReadOnly()
                    && vertices.remaining() == VERTEX_BYTES;
        }

        public long contentIdentity() {
            ByteBuffer bytes = vertices.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
            long hash = packageDigest ^ 0x9e3779b97f4a7c15L;
            while (bytes.hasRemaining()) hash = (hash ^ Byte.toUnsignedInt(bytes.get())) * 0x100000001b3L;
            long positive = hash & Long.MAX_VALUE;
            return positive == 0L ? 1L : positive;
        }
    }

    public record Scene(Input input, long contentIdentity, BufferResource vertices,
            AccelerationStructureTriangleGeometry geometry, AccelerationStructureResource blas,
            BuildBottomLevelAccelerationStructureCommand blasBuild, AccelerationStructureInstance instance,
            AccelerationStructureResource tlas, BuildTopLevelAccelerationStructureCommand tlasBuild,
            TextureView output) {
        public Scene {
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(vertices, "vertices");
            Objects.requireNonNull(geometry, "geometry");
            Objects.requireNonNull(blas, "blas");
            Objects.requireNonNull(blasBuild, "blasBuild");
            Objects.requireNonNull(instance, "instance");
            Objects.requireNonNull(tlas, "tlas");
            Objects.requireNonNull(tlasBuild, "tlasBuild");
            Objects.requireNonNull(output, "output");
            if (contentIdentity != input.contentIdentity()
                    || geometry.vertices().resource() != vertices
                    || geometry.vertices().range().offsetBytes() != 0L
                    || geometry.vertices().range().lengthBytes() != VERTEX_BYTES
                    || geometry.vertexCount() != VERTEX_COUNT || geometry.vertexStrideBytes() != VERTEX_STRIDE_BYTES
                    || !blasBuild.destination().equals(blas) || !tlasBuild.destination().equals(tlas)
                    || !tlasBuild.instances().equals(List.of(instance))) {
                throw new IllegalArgumentException("stage 1 scene ABI is inconsistent");
            }
        }

        public int blasCount() { return 1; }
        public int tlasInstanceCount() { return 1; }
    }
}
