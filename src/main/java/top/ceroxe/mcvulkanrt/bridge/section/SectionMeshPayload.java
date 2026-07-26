package top.ceroxe.mcvulkanrt.bridge.section;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import top.ceroxe.rt.renderer.api.MeshAsset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Map;

/**
 * Immutable direct-buffer snapshot of one complete Minecraft section.
 *
 * <p>The 26.2 section compiler owns recyclable native builders. A worker must
 * therefore copy the completed slices before returning those builders, while
 * the RT API must retain storage without another full Java-array copy. Read-only
 * direct buffers satisfy both ownership rules.</p>
 */
public final class SectionMeshPayload {
    private static final long FALLBACK_MATERIAL_ID = 1L;
    private static final FloatBuffer EMPTY_FLOATS = emptyFloatBuffer();
    private static final IntBuffer EMPTY_INTS = emptyIntBuffer();

    private final FloatBuffer positions;
    private final FloatBuffer textureCoordinates;
    private final FloatBuffer lightmapCoordinates;
    private final IntBuffer vertexColors;
    private final IntBuffer triangleIndices;
    private final LongBuffer triangleMaterialIds;

    private SectionMeshPayload(
            FloatBuffer positions,
            FloatBuffer textureCoordinates,
            FloatBuffer lightmapCoordinates,
            IntBuffer vertexColors,
            IntBuffer triangleIndices,
            LongBuffer triangleMaterialIds
    ) {
        this.positions = positions;
        this.textureCoordinates = textureCoordinates;
        this.lightmapCoordinates = lightmapCoordinates;
        this.vertexColors = vertexColors;
        this.triangleIndices = triangleIndices;
        this.triangleMaterialIds = triangleMaterialIds;
    }

    public static SectionMeshPayload decode(SectionCompiler.Results results) {
        int vertexCount = 0;
        int indexCount = 0;
        for (MeshData mesh : results.renderedLayers.values()) {
            MeshData.DrawState draw = mesh.drawState();
            requireBlockQuads(draw);
            vertexCount = Math.addExact(vertexCount, draw.vertexCount());
            indexCount = Math.addExact(indexCount, effectiveIndexCount(mesh));
        }
        if (vertexCount == 0) {
            return new SectionMeshPayload(
                    EMPTY_FLOATS, EMPTY_FLOATS, EMPTY_FLOATS,
                    EMPTY_INTS, EMPTY_INTS, emptyLongBuffer()
            );
        }
        if (indexCount == 0 || indexCount % 3 != 0) {
            throw new IllegalStateException("section mesh did not resolve to complete triangles");
        }

        FloatBuffer positions = directFloats(Math.multiplyExact(vertexCount, 3));
        FloatBuffer uvs = directFloats(Math.multiplyExact(vertexCount, 2));
        FloatBuffer lightmapUvs = directFloats(Math.multiplyExact(vertexCount, 2));
        IntBuffer colors = directInts(vertexCount);
        IntBuffer indices = directInts(indexCount);
        LongBuffer materials = directLongs(indexCount / 3);

        int baseVertex = 0;
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            MeshData mesh = entry.getValue();
            MeshData.DrawState draw = mesh.drawState();
            copyVertices(mesh, draw, positions, uvs, lightmapUvs, colors);
            copyIndices(mesh, draw, baseVertex, indices);
            int triangles = effectiveIndexCount(mesh) / 3;
            for (int i = 0; i < triangles; i++) {
                materials.put(FALLBACK_MATERIAL_ID);
            }
            baseVertex = Math.addExact(baseVertex, draw.vertexCount());
        }

        return new SectionMeshPayload(
                readOnly(flip(positions)),
                readOnly(flip(uvs)),
                readOnly(flip(lightmapUvs)),
                readOnly(flip(colors)),
                readOnly(flip(indices)),
                readOnly(flip(materials))
        );
    }

    public boolean isEmpty() {
        return !positions.hasRemaining();
    }

    /**
     * Estimates the bytes copied into provider GPUScene staging for this mesh.
     *
     * <p>The source material identities are resolved to 32-bit stable slots by the
     * provider, so their staging cost is one integer per triangle rather than the
     * 64-bit identity storage retained by this immutable payload.</p>
     */
    public long estimatedGpuUploadBytes() {
        long bytes = Math.multiplyExact((long) positions.remaining(), Float.BYTES);
        bytes = Math.addExact(bytes,
                Math.multiplyExact((long) textureCoordinates.remaining(), Float.BYTES));
        bytes = Math.addExact(bytes,
                Math.multiplyExact((long) lightmapCoordinates.remaining(), Float.BYTES));
        bytes = Math.addExact(bytes,
                Math.multiplyExact((long) vertexColors.remaining(), Integer.BYTES));
        bytes = Math.addExact(bytes,
                Math.multiplyExact((long) triangleIndices.remaining(), Integer.BYTES));
        return Math.addExact(bytes,
                Math.multiplyExact((long) triangleMaterialIds.remaining(), Integer.BYTES));
    }

    public MeshAsset toMeshAsset(long meshId) {
        if (isEmpty()) {
            throw new IllegalStateException("an empty section cannot create an RT mesh asset");
        }
        return MeshAsset.wrapImmutableDirect(
                meshId,
                positions,
                EMPTY_FLOATS,
                EMPTY_FLOATS,
                textureCoordinates,
                lightmapCoordinates,
                vertexColors,
                triangleIndices,
                triangleMaterialIds
        );
    }

    private static void requireBlockQuads(MeshData.DrawState draw) {
        if (!DefaultVertexFormat.BLOCK.equals(draw.format())) {
            throw new IllegalStateException("unexpected 26.2 section vertex format: " + draw.format());
        }
        if (draw.primitiveTopology() != PrimitiveTopology.QUADS) {
            throw new IllegalStateException("unexpected 26.2 section topology: " + draw.primitiveTopology());
        }
        if (draw.vertexCount() % 4 != 0) {
            throw new IllegalStateException("quad section layer has an incomplete vertex group");
        }
    }

    private static int effectiveIndexCount(MeshData mesh) {
        return mesh.indexBuffer() == null
                ? Math.multiplyExact(mesh.drawState().vertexCount() / 4, 6)
                : mesh.drawState().indexCount();
    }

    private static void copyVertices(
            MeshData mesh,
            MeshData.DrawState draw,
            FloatBuffer positions,
            FloatBuffer uvs,
            FloatBuffer lightmapUvs,
            IntBuffer colors
    ) {
        VertexFormat format = draw.format();
        VertexFormatElement position = requiredElement(format, DefaultVertexFormat.POSITION_SEMANTIC_NAME);
        VertexFormatElement color = requiredElement(format, DefaultVertexFormat.COLOR_SEMANTIC_NAME);
        VertexFormatElement uv0 = requiredElement(format, DefaultVertexFormat.UV0_SEMANTIC_NAME);
        VertexFormatElement uv2 = requiredElement(format, DefaultVertexFormat.UV2_SEMANTIC_NAME);
        ByteBuffer source = mesh.vertexBuffer().duplicate().order(ByteOrder.nativeOrder());
        int start = source.position();
        int stride = format.getVertexSize();
        for (int vertex = 0; vertex < draw.vertexCount(); vertex++) {
            int base = Math.addExact(start, Math.multiplyExact(vertex, stride));
            int positionBase = Math.addExact(base, position.offset());
            positions.put(source.getFloat(positionBase));
            positions.put(source.getFloat(positionBase + Float.BYTES));
            positions.put(source.getFloat(positionBase + Float.BYTES * 2));

            int uvBase = Math.addExact(base, uv0.offset());
            uvs.put(source.getFloat(uvBase));
            uvs.put(source.getFloat(uvBase + Float.BYTES));

            int lightBase = Math.addExact(base, uv2.offset());
            lightmapUvs.put(normalizedLightCoordinate(source.getShort(lightBase)));
            lightmapUvs.put(normalizedLightCoordinate(source.getShort(lightBase + Short.BYTES)));

            int colorBase = Math.addExact(base, color.offset());
            int packedRgba = Byte.toUnsignedInt(source.get(colorBase))
                    | Byte.toUnsignedInt(source.get(colorBase + 1)) << 8
                    | Byte.toUnsignedInt(source.get(colorBase + 2)) << 16
                    | Byte.toUnsignedInt(source.get(colorBase + 3)) << 24;
            colors.put(packedRgba);
        }
    }

    private static void copyIndices(
            MeshData mesh,
            MeshData.DrawState draw,
            int baseVertex,
            IntBuffer destination
    ) {
        ByteBuffer custom = mesh.indexBuffer();
        if (custom == null) {
            for (int vertex = 0; vertex < draw.vertexCount(); vertex += 4) {
                destination.put(baseVertex + vertex);
                destination.put(baseVertex + vertex + 1);
                destination.put(baseVertex + vertex + 2);
                destination.put(baseVertex + vertex + 2);
                destination.put(baseVertex + vertex + 3);
                destination.put(baseVertex + vertex);
            }
            return;
        }

        ByteBuffer source = custom.duplicate().order(ByteOrder.nativeOrder());
        for (int i = 0; i < draw.indexCount(); i++) {
            int localIndex;
            if (draw.indexType() == IndexType.SHORT) {
                localIndex = Short.toUnsignedInt(source.getShort());
            } else if (draw.indexType() == IndexType.INT) {
                localIndex = source.getInt();
            } else {
                throw new IllegalStateException("unsupported section index type: " + draw.indexType());
            }
            if (localIndex < 0 || localIndex >= draw.vertexCount()) {
                throw new IllegalStateException("section index exceeds its layer vertex range");
            }
            destination.put(Math.addExact(baseVertex, localIndex));
        }
    }

    private static VertexFormatElement requiredElement(VertexFormat format, String name) {
        VertexFormatElement result = format.getElement(name);
        if (result == null) {
            throw new IllegalStateException("section vertex format has no " + name + " element");
        }
        return result;
    }

    private static float normalizedLightCoordinate(short packedCoordinate) {
        int coordinate = Short.toUnsignedInt(packedCoordinate);
        if (coordinate > 240) {
            throw new IllegalStateException("Minecraft light coordinate exceeds the 0..240 range");
        }
        return coordinate / 240.0F;
    }

    private static FloatBuffer directFloats(int elements) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(elements, Float.BYTES))
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static IntBuffer directInts(int elements) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(elements, Integer.BYTES))
                .order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private static LongBuffer directLongs(int elements) {
        return ByteBuffer.allocateDirect(Math.multiplyExact(elements, Long.BYTES))
                .order(ByteOrder.nativeOrder()).asLongBuffer();
    }

    private static FloatBuffer emptyFloatBuffer() {
        return directFloats(0).asReadOnlyBuffer();
    }

    private static IntBuffer emptyIntBuffer() {
        return directInts(0).asReadOnlyBuffer();
    }

    private static LongBuffer emptyLongBuffer() {
        return directLongs(0).asReadOnlyBuffer();
    }

    private static FloatBuffer flip(FloatBuffer buffer) {
        buffer.flip();
        return buffer;
    }

    private static IntBuffer flip(IntBuffer buffer) {
        buffer.flip();
        return buffer;
    }

    private static LongBuffer flip(LongBuffer buffer) {
        buffer.flip();
        return buffer;
    }

    private static FloatBuffer readOnly(FloatBuffer buffer) {
        return buffer.asReadOnlyBuffer();
    }

    private static IntBuffer readOnly(IntBuffer buffer) {
        return buffer.asReadOnlyBuffer();
    }

    private static LongBuffer readOnly(LongBuffer buffer) {
        return buffer.asReadOnlyBuffer();
    }
}
