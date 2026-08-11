package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact 24-segment, two-strip expansion of vanilla's frame-local leash curve. */
final class RtTransientLeashMeshBuilder {
    private static final int SEGMENTS = 24;
    private static final int VERTICES_PER_STRIP = (SEGMENTS + 1) * 2;
    private static final int TRIANGLES_PER_STRIP = VERTICES_PER_STRIP - 2;

    MeshAsset build(RtLeashPayloadBuffer source, long meshId, long materialId) {
        int leashes = source.size();
        if (leashes <= 0) throw new IllegalArgumentException("leash payload is empty");
        int vertices = Math.multiplyExact(leashes, VERTICES_PER_STRIP * 2);
        int triangles = Math.multiplyExact(leashes, TRIANGLES_PER_STRIP * 2);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(triangles, 3)];
        long[] triangleMaterials = new long[triangles];

        int vertexCursor = 0;
        int triangleCursor = 0;
        for (int leash = 0; leash < leashes; leash++) {
            float dx = checkedFloat(source.endX(leash) - source.startX(leash));
            float dy = checkedFloat(source.endY(leash) - source.startY(leash));
            float dz = checkedFloat(source.endZ(leash) - source.startZ(leash));
            float horizontalLength = (float) Math.sqrt(dx * dx + dz * dz);
            if (!(horizontalLength > 0.0F) || !Float.isFinite(horizontalLength)) {
                throw new IllegalArgumentException("leash horizontal span is degenerate");
            }
            float dxOffset = dz / horizontalLength * 0.025F;
            float dzOffset = dx / horizontalLength * 0.025F;
            int firstStrip = vertexCursor;
            for (int step = 0; step <= SEGMENTS; step++) {
                appendPair(source, leash, step, false, 0.05F,
                        dx, dy, dz, dxOffset, dzOffset,
                        positions, normals, lightmap, colors, vertexCursor);
                vertexCursor += 2;
            }
            triangleCursor = appendStripIndices(
                    firstStrip, indices, triangleMaterials, triangleCursor, materialId
            );
            int secondStrip = vertexCursor;
            for (int step = SEGMENTS; step >= 0; step--) {
                appendPair(source, leash, step, true, 0.0F,
                        dx, dy, dz, dxOffset, dzOffset,
                        positions, normals, lightmap, colors, vertexCursor);
                vertexCursor += 2;
            }
            triangleCursor = appendStripIndices(
                    secondStrip, indices, triangleMaterials, triangleCursor, materialId
            );
        }
        return MeshAsset.builder(meshId, positions, indices, triangleMaterials)
                .normals(normals)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    private static void appendPair(
            RtLeashPayloadBuffer source,
            int leash,
            int step,
            boolean backwards,
            float fudge,
            float dx,
            float dy,
            float dz,
            float dxOffset,
            float dzOffset,
            float[] positions,
            float[] normals,
            float[] lightmap,
            int[] colors,
            int vertex
    ) {
        float progress = step / (float) SEGMENTS;
        float x = dx * progress;
        float y = source.slack(leash)
                ? dy > 0.0F
                ? dy * progress * progress
                : dy - dy * (1.0F - progress) * (1.0F - progress)
                : dy * progress;
        float z = dz * progress;
        float modifier = step % 2 == (backwards ? 1 : 0) ? 0.7F : 1.0F;
        int rgba8 = rgba8(modifier);
        int block = (int) (source.startBlockLight(leash)
                + progress * (source.endBlockLight(leash) - source.startBlockLight(leash)));
        int sky = (int) (source.startSkyLight(leash)
                + progress * (source.endSkyLight(leash) - source.startSkyLight(leash)));
        put(source, leash, vertex,
                x - dxOffset, y + fudge, z + dzOffset,
                block, sky, rgba8, positions, normals, lightmap, colors);
        put(source, leash, vertex + 1,
                x + dxOffset, y + 0.05F - fudge, z - dzOffset,
                block, sky, rgba8, positions, normals, lightmap, colors);
    }

    private static void put(
            RtLeashPayloadBuffer source,
            int leash,
            int vertex,
            float x,
            float y,
            float z,
            int block,
            int sky,
            int rgba8,
            float[] positions,
            float[] normals,
            float[] lightmap,
            int[] colors
    ) {
        x += checkedFloat(source.offsetX(leash));
        y += checkedFloat(source.offsetY(leash));
        z += checkedFloat(source.offsetZ(leash));
        int position = vertex * 3;
        positions[position] = transform(source, leash, 0, x, y, z);
        positions[position + 1] = transform(source, leash, 1, x, y, z);
        positions[position + 2] = transform(source, leash, 2, x, y, z);
        // Vanilla leash shading is vertex-color + lightmap only; normals are inert in that path.
        normals[position + 1] = 1.0F;
        int light = vertex * 2;
        lightmap[light] = block << 4;
        lightmap[light + 1] = sky << 4;
        colors[vertex] = rgba8;
    }

    private static float transform(
            RtLeashPayloadBuffer source,
            int leash,
            int row,
            float x,
            float y,
            float z
    ) {
        float value = source.transform(leash, row) * x
                + source.transform(leash, 4 + row) * y
                + source.transform(leash, 8 + row) * z
                + source.transform(leash, 12 + row);
        if (!Float.isFinite(value)) throw new IllegalArgumentException("leash transform overflow");
        return value;
    }

    private static int appendStripIndices(
            int firstVertex,
            int[] indices,
            long[] triangleMaterials,
            int triangle,
            long materialId
    ) {
        for (int offset = 0; offset < TRIANGLES_PER_STRIP; offset++) {
            int index = triangle * 3;
            if ((offset & 1) == 0) {
                indices[index] = firstVertex + offset;
                indices[index + 1] = firstVertex + offset + 1;
            } else {
                indices[index] = firstVertex + offset + 1;
                indices[index + 1] = firstVertex + offset;
            }
            indices[index + 2] = firstVertex + offset + 2;
            triangleMaterials[triangle] = materialId;
            triangle++;
        }
        return triangle;
    }

    private static int rgba8(float modifier) {
        int red = (int) Math.floor(0.5F * modifier * 255.0F);
        int green = (int) Math.floor(0.4F * modifier * 255.0F);
        int blue = (int) Math.floor(0.3F * modifier * 255.0F);
        return RtRgba8.fromRgbAlpha(red << 16 | green << 8 | blue, 0xff);
    }

    private static float checkedFloat(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("leash coordinate overflow");
        return result;
    }
}
