package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.MeshData;

/** An owned CPU copy; no MeshData, native memory or GPU resource escapes compilation. */
public final class TerrainMesh {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    public final long id = NEXT_ID.incrementAndGet();
    private final byte[] vertices;
    private final int[] indices;
    public final int vertexCount;
    public final boolean cutout;

    private TerrainMesh(byte[] vertices, int[] indices, int vertexCount, boolean cutout) {
        this.vertices = vertices;
        this.indices = indices;
        this.vertexCount = vertexCount;
        this.cutout = cutout;
    }

    public static TerrainMesh copy(MeshData mesh, boolean cutout) {
        var state = mesh.drawState();
        if (state.format().getVertexSize() != 28 || state.primitiveTopology() != PrimitiveTopology.QUADS) {
            throw new IllegalArgumentException("Unsupported terrain vertex layout/topology");
        }
        int count = state.vertexCount();
        if (count < 0 || count % 4 != 0 || state.indexCount() != count / 4 * 6) {
            throw new IllegalArgumentException("Invalid quad counts");
        }
        byte[] vertices = new byte[Math.multiplyExact(count, 28)];
        ByteBuffer source = mesh.vertexBuffer().duplicate();
        if (source.remaining() != vertices.length) throw new IllegalArgumentException("Invalid vertex byte count");
        source.get(vertices);
        int[] indices = new int[state.indexCount()];
        if (mesh.indexBuffer() == null) {
            for (int q = 0, i = 0; q < count; q += 4) {
                indices[i++] = q; indices[i++] = q + 1; indices[i++] = q + 2;
                indices[i++] = q + 2; indices[i++] = q + 3; indices[i++] = q;
            }
        } else {
            ByteBuffer ib = mesh.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
            for (int i = 0; i < indices.length; i++) {
                indices[i] = state.indexType().bytes == 2 ? Short.toUnsignedInt(ib.getShort()) : ib.getInt();
                if (indices[i] < 0 || indices[i] >= count) throw new IllegalArgumentException("Invalid terrain index");
            }
        }
        return new TerrainMesh(vertices, indices, count, cutout);
    }

    public ByteBuffer vertices() { return ByteBuffer.wrap(vertices).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN); }
    public int indexCount() { return indices.length; }
    public int index(int i) { return indices[i]; }
}
