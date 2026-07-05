package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.List;
import java.util.Objects;

public final class SectionMeshBuilder {
    private static final int COMPONENTS_PER_VERTEX = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int INDICES_PER_FACE = 6;

    public SectionTriangleMesh build(SectionGeometrySnapshot geometry) {
        Objects.requireNonNull(geometry, "geometry");

        List<SectionFace> faces = geometry.faces();
        short[] positions = new short[faces.size() * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX];
        int[] indices = new int[faces.size() * INDICES_PER_FACE];
        int[] faceBlockStateIds = new int[faces.size()];
        byte[] faceFluidAmounts = new byte[faces.size()];
        byte[] faceDirections = new byte[faces.size()];

        for (int faceIndex = 0; faceIndex < faces.size(); faceIndex++) {
            SectionFace face = faces.get(faceIndex);
            int vertexBase = faceIndex * VERTICES_PER_FACE;
            int positionBase = vertexBase * COMPONENTS_PER_VERTEX;
            writeFaceVertices(face, positions, positionBase);

            int indexBase = faceIndex * INDICES_PER_FACE;
            indices[indexBase] = vertexBase;
            indices[indexBase + 1] = vertexBase + 1;
            indices[indexBase + 2] = vertexBase + 2;
            indices[indexBase + 3] = vertexBase;
            indices[indexBase + 4] = vertexBase + 2;
            indices[indexBase + 5] = vertexBase + 3;

            faceBlockStateIds[faceIndex] = face.blockStateId();
            faceFluidAmounts[faceIndex] = (byte) face.fluidAmount();
            faceDirections[faceIndex] = (byte) face.direction().ordinal();
        }

        return new SectionTriangleMesh(geometry.key(), positions, indices, faceBlockStateIds, faceFluidAmounts, faceDirections);
    }

    private static void writeFaceVertices(SectionFace face, short[] positions, int offset) {
        int x0 = face.x();
        int y0 = face.y();
        int z0 = face.z();
        int x1 = x0 + 1;
        int y1 = y0 + 1;
        int z1 = z0 + 1;

        switch (face.direction()) {
            case NEGATIVE_X -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z1);
                writeVertex(positions, offset + 6, x0, y1, z1);
                writeVertex(positions, offset + 9, x0, y1, z0);
            }
            case POSITIVE_X -> {
                writeVertex(positions, offset, x1, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, y1, z0);
                writeVertex(positions, offset + 9, x1, y1, z1);
            }
            case NEGATIVE_Y -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, y0, z1);
                writeVertex(positions, offset + 9, x0, y0, z1);
            }
            case POSITIVE_Y -> {
                writeVertex(positions, offset, x0, y1, z1);
                writeVertex(positions, offset + 3, x1, y1, z1);
                writeVertex(positions, offset + 6, x1, y1, z0);
                writeVertex(positions, offset + 9, x0, y1, z0);
            }
            case NEGATIVE_Z -> {
                writeVertex(positions, offset, x1, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z0);
                writeVertex(positions, offset + 6, x0, y1, z0);
                writeVertex(positions, offset + 9, x1, y1, z0);
            }
            case POSITIVE_Z -> {
                writeVertex(positions, offset, x0, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z1);
                writeVertex(positions, offset + 6, x1, y1, z1);
                writeVertex(positions, offset + 9, x0, y1, z1);
            }
        }
    }

    private static void writeVertex(short[] positions, int offset, int x, int y, int z) {
        positions[offset] = (short) x;
        positions[offset + 1] = (short) y;
        positions[offset + 2] = (short) z;
    }
}
