package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TorchFlameEmission;
import top.ceroxe.rt.renderer.api.OpticalTriangleEmitter;
import top.ceroxe.rt.renderer.api.Rgb;

/** Baked torch triangles only, in section coordinates and sprite-local UVs. */
final class TorchEmitterGeometry {
    // Bound the local caustic trace to one section's width; this is not attenuation.
    static final float REACH = 16f;

    private record Vertex(double x, double y, double z, double u, double v, double alpha) {}
    record Face(Vertex a, Vertex b, Vertex c, boolean masked) {}

    private TorchEmitterGeometry() {}

    static List<Face> capture(TerrainMesh mesh, AtlasReader atlas) {
        var torch = atlas == null ? null : atlas.torchTile();
        if (torch == null) return List.of();
        boolean packed = mesh.sharesOpaquePositions();
        if (packed && !mesh.hasOpaqueAppearance()) return List.of();
        var tiles = atlas.mapping(mesh);
        int first = 0;
        while (first < tiles.length && tiles[first] != torch) first++;
        if (first == tiles.length) return List.of();

        var faces = new ArrayList<Face>();
        var vertices = packed ? null : mesh.vertices();
        var positions = packed ? mesh.shadowPositions() : null;
        boolean masked = mesh.layer != ChunkSectionLayer.SOLID;
        if (mesh.sequentialQuads()) {
            for (int quad = first; quad < tiles.length; quad++) {
                if (tiles[quad] != torch) continue;
                int i = quad * 4;
                var a = vertex(mesh, torch, vertices, positions, i);
                var b = vertex(mesh, torch, vertices, positions, i + 1);
                var c = vertex(mesh, torch, vertices, positions, i + 2);
                var d = vertex(mesh, torch, vertices, positions, i + 3);
                if (!mesh.emissiveVertex(i)) faces.add(new Face(a, b, c, masked));
                if (!mesh.emissiveVertex(i + 2)) faces.add(new Face(c, d, a, masked));
            }
            return faces;
        }
        for (int i = 0; i < mesh.indexCount(); i += 3) {
            int a = mesh.index(i);
            if (tiles[a / 4] != torch || mesh.emissiveVertex(a)) continue;
            int b = mesh.index(i + 1), c = mesh.index(i + 2);
            // Terrain conversion requires each textured triangle to use one quad's tile.
            if (a / 4 != b / 4 || a / 4 != c / 4) continue;
            faces.add(new Face(vertex(mesh, torch, vertices, positions, a), vertex(mesh, torch, vertices, positions, b),
                    vertex(mesh, torch, vertices, positions, c), masked));
        }
        return faces;
    }

    private static Vertex vertex(TerrainMesh mesh, AtlasReader.Tile tile, ByteBuffer vertices, FloatBuffer positions, int i) {
        int offset = i * mesh.vertexStride();
        float u = vertices == null ? mesh.opaqueAtlasUv(i, 0) : vertices.getFloat(offset + 16);
        float v = vertices == null ? mesh.opaqueAtlasUv(i, 1) : vertices.getFloat(offset + 20);
        u = (u - tile.u0) / (tile.u1 - tile.u0);
        v = (v - tile.v0) / (tile.v1 - tile.v0);
        if (vertices == null) return new Vertex(positions.get(i * 3), positions.get(i * 3 + 1), positions.get(i * 3 + 2), u, v,
                mesh.cutout ? (mesh.opaqueColor(i) >>> 24) / 255f : 1);
        return new Vertex(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8), u, v,
                (vertices.getInt(offset + 12) >>> 24) / 255f);
    }

    static List<OpticalTriangleEmitter> emit(List<Face> faces, List<TorchFlameEmission.Patch> patches,
            TerrainFrame.Location location) {
        if (patches.isEmpty() || faces.isEmpty()) return List.of();
        var output = new ArrayList<OpticalTriangleEmitter>();
        var polygon = new Polygon();
        for (var face : faces) {
            var a = face.a;
            var b = face.b;
            var c = face.c;
            double minU = Math.min(a.u, Math.min(b.u, c.u)), maxU = Math.max(a.u, Math.max(b.u, c.u));
            double minV = Math.min(a.v, Math.min(b.v, c.v)), maxV = Math.max(a.v, Math.max(b.v, c.v));
            for (var patch : patches) {
                // Half-open upper bounds also assign a constant UV on a texel border to only one patch.
                if (minU >= patch.u1() || maxU < patch.u0() || minV >= patch.v1() || maxV < patch.v0()) continue;
                if (face.masked && patch.opacity() < TorchFlameEmission.ALPHA_CUTOFF) continue;
                polygon.reset();
                if (!polygon.clip(a.u - patch.u0(), b.u - patch.u0(), c.u - patch.u0())
                        || !polygon.clip(patch.u1() - a.u, patch.u1() - b.u, patch.u1() - c.u)
                        || !polygon.clip(a.v - patch.v0(), b.v - patch.v0(), c.v - patch.v0())
                        || !polygon.clip(patch.v1() - a.v, patch.v1() - b.v, patch.v1() - c.v)) continue;
                if (face.masked && !polygon.clip(alphaDistance(a, patch), alphaDistance(b, patch), alphaDistance(c, patch))) continue;
                polygon.emit(face, location, patch.radiance(), output);
            }
        }
        return output.isEmpty() ? List.of() : output;
    }

    private static double alphaDistance(Vertex vertex, TorchFlameEmission.Patch patch) {
        return vertex.alpha * patch.opacity() - TorchFlameEmission.ALPHA_CUTOFF;
    }

    /** Clips in barycentric coordinates: mirrored UVs and rotated faces keep the original winding. */
    private static final class Polygon {
        // Three input vertices plus at most one per clipping plane, two weights per vertex.
        private double[] vertices = new double[16], scratch = new double[16];
        private int size;

        void reset() {
            vertices[0] = 0; vertices[1] = 0;
            vertices[2] = 1; vertices[3] = 0;
            vertices[4] = 0; vertices[5] = 1;
            size = 3;
        }

        boolean clip(double atA, double atB, double atC) {
            int written = 0;
            double slopeB = atB - atA, slopeC = atC - atA;
            double prevB = vertices[(size - 1) * 2], prevC = vertices[(size - 1) * 2 + 1];
            double previous = atA + slopeB * prevB + slopeC * prevC;
            for (int i = 0; i < size * 2; i += 2) {
                double b = vertices[i], c = vertices[i + 1];
                double current = atA + slopeB * b + slopeC * c;
                if ((previous < 0 && current > 0) || (previous > 0 && current < 0)) {
                    double t = previous / (previous - current);
                    scratch[written++] = prevB + (b - prevB) * t;
                    scratch[written++] = prevC + (c - prevC) * t;
                }
                if (current >= 0) { scratch[written++] = b; scratch[written++] = c; }
                previous = current;
                prevB = b;
                prevC = c;
            }
            size = written / 2;
            var swap = vertices; vertices = scratch; scratch = swap;
            return size >= 3;
        }

        void emit(Face face, TerrainFrame.Location location, Rgb radiance, List<OpticalTriangleEmitter> output) {
            var a = face.a;
            double bx = face.b.x - a.x, by = face.b.y - a.y, bz = face.b.z - a.z;
            double cx = face.c.x - a.x, cy = face.c.y - a.y, cz = face.c.z - a.z;
            double b = vertices[0], c = vertices[1];
            double x = location.x() + (a.x + bx * b + cx * c);
            double y = location.y() + (a.y + by * b + cy * c);
            double z = location.z() + (a.z + bz * b + cz * c);
            if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) return;
            for (int i = 2; i < (size - 1) * 2; i += 2) {
                double ub = vertices[i] - b, uc = vertices[i + 1] - c;
                double vb = vertices[i + 2] - b, vc = vertices[i + 3] - c;
                // Reject edge-only intersection and roundoff fragments on a clip boundary.
                if (ub * vc - uc * vb <= 1e-14) continue;
                float ux = (float)(bx * ub + cx * uc), uy = (float)(by * ub + cy * uc), uz = (float)(bz * ub + cz * uc);
                float vx = (float)(bx * vb + cx * vc), vy = (float)(by * vb + cy * vc), vz = (float)(bz * vb + cz * vc);
                double nx = (double)uy * vz - (double)uz * vy, ny = (double)uz * vx - (double)ux * vz, nz = (double)ux * vy - (double)uy * vx;
                float area = (float)(.5 * Math.sqrt(nx * nx + ny * ny + nz * nz));
                if (!(area > 0 && Float.isFinite(area))) continue;
                // The ordinary standing and wall torch flame is not a waterlogged source.
                output.add(new OpticalTriangleEmitter(x, y, z, ux, uy, uz, vx, vy, vz, radiance, REACH, List.of()));
            }
        }
    }
}
