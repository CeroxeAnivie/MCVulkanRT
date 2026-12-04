package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import java.nio.ByteBuffer;
import org.joml.Intersectionf;
import org.joml.Vector3f;

/** Decodes the nearest point on each camera-relative quad for back-to-front sorting. */
public final class TranslucentQuadSorting {
    private static final Vector3f ORIGIN = new Vector3f();

    private final Vector3f a = new Vector3f();
    private final Vector3f b = new Vector3f();
    private final Vector3f c = new Vector3f();
    private final Vector3f d = new Vector3f();
    private final Vector3f edge = new Vector3f();
    private final Vector3f normal = new Vector3f();
    private final Vector3f first = new Vector3f();
    private final Vector3f second = new Vector3f();

    public void decode(ByteBuffer vertices, int stride, int positionOffset, CompactVectorArray points, int output, int quads) {
        int offset = vertices.position() + positionOffset;
        for (int i = 0; i < quads; i++, offset += 4 * stride) {
            read(a, vertices, offset);
            read(b, vertices, offset + stride);
            read(c, vertices, offset + 2 * stride);
            read(d, vertices, offset + 3 * stride);
            points.set(output + i, closestQuadPoint());
        }
    }

    public float distanceSquared(float[] vertices, int offset, float x, float y, float z) {
        relative(a, vertices, offset, x, y, z);
        relative(b, vertices, offset + 3, x, y, z);
        relative(c, vertices, offset + 6, x, y, z);
        relative(d, vertices, offset + 9, x, y, z);
        return closestQuadPoint().lengthSquared();
    }

    private Vector3f closestQuadPoint() {
        // Match the triangles written by MeshData.SortState, including nonplanar quads.
        closestTrianglePoint(a, b, c, first);
        closestTrianglePoint(c, d, a, second);
        return first.lengthSquared() <= second.lengthSquared() ? first : second;
    }

    private static void read(Vector3f point, ByteBuffer vertices, int offset) {
        point.set(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8));
    }

    private static void relative(Vector3f point, float[] vertices, int offset, float x, float y, float z) {
        point.set(vertices[offset] - x, vertices[offset + 1] - y, vertices[offset + 2] - z);
    }

    private void closestTrianglePoint(Vector3f a, Vector3f b, Vector3f c, Vector3f output) {
        if (b.sub(a, edge).cross(c.sub(a, normal), normal).lengthSquared() > 0) {
            Intersectionf.findClosestPointOnTriangle(a, b, c, ORIGIN, output);
            return;
        }

        // A collapsed triangle covers the segment joining its two most distant vertices.
        float ab = a.distanceSquared(b);
        float bc = b.distanceSquared(c);
        float ca = c.distanceSquared(a);
        if (ab >= bc && ab >= ca) closestSegmentPoint(a, b, ab, output);
        else if (bc >= ca) closestSegmentPoint(b, c, bc, output);
        else closestSegmentPoint(c, a, ca, output);
    }

    private void closestSegmentPoint(Vector3f a, Vector3f b, float lengthSquared, Vector3f output) {
        if (lengthSquared == 0) {
            output.set(a);
            return;
        }
        float t = Math.clamp(-a.dot(b.sub(a, edge)) / lengthSquared, 0, 1);
        output.set(a).fma(t, edge);
    }
}
