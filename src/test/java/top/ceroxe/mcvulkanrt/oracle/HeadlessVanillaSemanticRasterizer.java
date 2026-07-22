package top.ceroxe.mcvulkanrt.oracle;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

/**
 * Deterministic CPU raster boundary for target-Jar SectionCompiler evidence.
 *
 * <p>This is not a replacement Minecraft renderer. Geometry, UV, vertex color,
 * light and winding must come from the real compiled trace; the caller supplies
 * the ownership/material facts captured immediately before MeshData erased them.</p>
 */
final class HeadlessVanillaSemanticRasterizer {
    private static final int MISS_MATERIAL = -1;

    private HeadlessVanillaSemanticRasterizer() {
    }

    static RtGBufferSnapshot rasterize(
            SectionRenderTrace trace,
            List<QuadSemantic> semantics,
            Camera camera,
            int width,
            int height,
            long frameSequence,
            int cameraMediumId
    ) {
        Objects.requireNonNull(trace, "trace");
        Objects.requireNonNull(semantics, "semantics");
        Objects.requireNonNull(camera, "camera");
        if (trace.quads().size() != semantics.size()) {
            throw new IllegalArgumentException("every compiled quad must have exactly one semantic owner");
        }
        if (width <= 0 || height <= 0 || cameraMediumId < 0 || cameraMediumId > 255) {
            throw new IllegalArgumentException("invalid semantic raster target");
        }
        int pixels = Math.multiplyExact(width, height);
        float[] depth = new float[pixels];
        Arrays.fill(depth, Float.POSITIVE_INFINITY);
        int[] normals = new int[pixels];
        int[] albedo = new int[pixels];
        int[] materials = new int[pixels];
        Arrays.fill(materials, MISS_MATERIAL);
        int[] emissive = new int[pixels];
        byte[] media = new byte[pixels];
        Arrays.fill(media, (byte) cameraMediumId);

        emitFragments(trace, semantics, camera, width, height, null,
                (pixel, candidateDepth, quad, semantic, sampledAlbedo) -> {
                    if (candidateDepth >= depth[pixel]) {
                        return;
                    }
                    depth[pixel] = candidateDepth;
                    normals[pixel] = quad.normalOct16();
                    materials[pixel] = semantic.voxelTypeId();
                    albedo[pixel] = sampledAlbedo;
                    emissive[pixel] = semantic.emissiveRgba8();
                });
        return new RtGBufferSnapshot(frameSequence, width, height, depth, normals, albedo, materials, emissive, media);
    }

    static ForwardColorSnapshot rasterizeForwardColor(
            SectionRenderTrace trace,
            List<QuadSemantic> semantics,
            Camera camera,
            int width,
            int height,
            long frameSequence,
            int clearRgba8
    ) {
        return rasterizeForwardColor(trace, semantics, camera, width, height, frameSequence, clearRgba8, null);
    }

    static ForwardColorSnapshot rasterizeForwardColor(
            SectionRenderTrace trace,
            List<QuadSemantic> semantics,
            Camera camera,
            int width,
            int height,
            long frameSequence,
            int clearRgba8,
            ForwardShading shading
    ) {
        Objects.requireNonNull(trace, "trace");
        Objects.requireNonNull(semantics, "semantics");
        Objects.requireNonNull(camera, "camera");
        if (trace.quads().size() != semantics.size()) {
            throw new IllegalArgumentException("every compiled quad must have exactly one semantic owner");
        }
        int pixels = Math.multiplyExact(width, height);
        float[] opaqueDepth = new float[pixels];
        Arrays.fill(opaqueDepth, Float.POSITIVE_INFINITY);
        int[] colors = new int[pixels];
        Arrays.fill(colors, clearRgba8);
        @SuppressWarnings("unchecked")
        ArrayList<ForwardFragment>[] translucent = (ArrayList<ForwardFragment>[]) new ArrayList<?>[pixels];

        emitFragments(trace, semantics, camera, width, height, shading,
                (pixel, candidateDepth, quad, semantic, sampledAlbedo) -> {
                    if (semantic.layer() == 2) {
                        ArrayList<ForwardFragment> fragments = translucent[pixel];
                        if (fragments == null) {
                            fragments = new ArrayList<>(2);
                            translucent[pixel] = fragments;
                        }
                        fragments.add(new ForwardFragment(candidateDepth, sampledAlbedo));
                    } else if (candidateDepth < opaqueDepth[pixel]) {
                        opaqueDepth[pixel] = candidateDepth;
                        colors[pixel] = sampledAlbedo;
                    }
                });

        for (int pixel = 0; pixel < pixels; pixel++) {
            ArrayList<ForwardFragment> fragments = translucent[pixel];
            if (fragments == null) {
                continue;
            }
            fragments.sort(Comparator.comparingDouble(ForwardFragment::depth).reversed());
            float writtenDepth = opaqueDepth[pixel];
            int destination = colors[pixel];
            for (ForwardFragment fragment : fragments) {
                if (fragment.depth() > writtenDepth) {
                    continue;
                }
                destination = blendTranslucent(fragment.rgba8(), destination);
                writtenDepth = fragment.depth();
            }
            colors[pixel] = destination;
        }
        return new ForwardColorSnapshot(frameSequence, width, height, colors);
    }

    private static void emitFragments(
            SectionRenderTrace trace,
            List<QuadSemantic> semantics,
            Camera camera,
            int width,
            int height,
            ForwardShading shading,
            FragmentConsumer consumer
    ) {
        int sectionOriginX = trace.key().x() << 4;
        int sectionOriginY = trace.key().y() << 4;
        int sectionOriginZ = trace.key().z() << 4;
        for (int quadIndex = 0; quadIndex < trace.quads().size(); quadIndex++) {
            SectionRenderTrace.Quad quad = trace.quads().get(quadIndex);
            QuadSemantic semantic = Objects.requireNonNull(semantics.get(quadIndex), "quad semantic");
            int[] positions = quad.positions();
            CameraVertex[] vertices = new CameraVertex[4];
            for (int vertex = 0; vertex < 4; vertex++) {
                double worldX = sectionOriginX + positions[vertex * 3] / 1024.0;
                double worldY = sectionOriginY + positions[vertex * 3 + 1] / 1024.0;
                double worldZ = sectionOriginZ + positions[vertex * 3 + 2] / 1024.0;
                vertices[vertex] = camera.transform(worldX, worldY, worldZ);
            }
            double[] sphericalDistances = distances(vertices, true);
            double[] cylindricalDistances = distances(vertices, false);
            rasterClippedTriangle(vertices[0], vertices[1], vertices[2], 0, 1, 2, camera, quad, semantic,
                    width, height, sphericalDistances, cylindricalDistances, shading, consumer);
            rasterClippedTriangle(vertices[0], vertices[2], vertices[3], 0, 2, 3, camera, quad, semantic,
                    width, height, sphericalDistances, cylindricalDistances, shading, consumer);
        }
    }

    private static double[] distances(CameraVertex[] vertices, boolean spherical) {
        double[] distances = new double[4];
        for (int vertex = 0; vertex < vertices.length; vertex++) {
            distances[vertex] = spherical ? vertices[vertex].sphericalDistance()
                    : vertices[vertex].cylindricalDistance();
        }
        return distances;
    }

    private static void rasterClippedTriangle(
            CameraVertex a,
            CameraVertex b,
            CameraVertex c,
            int vertexA,
            int vertexB,
            int vertexC,
            Camera camera,
            SectionRenderTrace.Quad quad,
            QuadSemantic semantic,
            int width,
            int height,
            double[] sphericalDistances,
            double[] cylindricalDistances,
            ForwardShading shading,
            FragmentConsumer consumer
    ) {
        List<ClipVertex> polygon = clipNearPlane(
                new ClipVertex(a.horizontal(), a.vertical(), a.depth(), 1.0, 0.0, 0.0),
                new ClipVertex(b.horizontal(), b.vertical(), b.depth(), 0.0, 1.0, 0.0),
                new ClipVertex(c.horizontal(), c.vertical(), c.depth(), 0.0, 0.0, 1.0),
                camera.nearPlane()
        );
        if (polygon.size() < 3) {
            return;
        }
        RasterVertex first = camera.project(polygon.getFirst(), width, height);
        for (int index = 1; index + 1 < polygon.size(); index++) {
            rasterTriangle(
                    first,
                    camera.project(polygon.get(index), width, height),
                    camera.project(polygon.get(index + 1), width, height),
                    vertexA,
                    vertexB,
                    vertexC,
                    quad,
                    semantic,
                    width,
                    height,
                    sphericalDistances,
                    cylindricalDistances,
                    shading,
                    consumer
            );
        }
    }

    private static void rasterTriangle(
            RasterVertex a,
            RasterVertex b,
            RasterVertex c,
            int vertexA,
            int vertexB,
            int vertexC,
            SectionRenderTrace.Quad quad,
            QuadSemantic semantic,
            int width,
            int height,
            double[] sphericalDistances,
            double[] cylindricalDistances,
            ForwardShading shading,
            FragmentConsumer consumer
    ) {
        double area = edge(a.x(), a.y(), b.x(), b.y(), c.x(), c.y());
        if (Math.abs(area) < 1.0e-12) {
            return;
        }
        int minX = clamp((int) Math.floor(Math.min(a.x(), Math.min(b.x(), c.x()))), 0, width - 1);
        int maxX = clamp((int) Math.ceil(Math.max(a.x(), Math.max(b.x(), c.x()))), 0, width - 1);
        int minY = clamp((int) Math.floor(Math.min(a.y(), Math.min(b.y(), c.y()))), 0, height - 1);
        int maxY = clamp((int) Math.ceil(Math.max(a.y(), Math.max(b.y(), c.y()))), 0, height - 1);
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                double sampleX = x + 0.5;
                double sampleY = y + 0.5;
                double edgeA = edge(b.x(), b.y(), c.x(), c.y(), sampleX, sampleY);
                double edgeB = edge(c.x(), c.y(), a.x(), a.y(), sampleX, sampleY);
                double edgeC = edge(a.x(), a.y(), b.x(), b.y(), sampleX, sampleY);
                if (!insideTopLeft(edgeA, b, c, area)
                        || !insideTopLeft(edgeB, c, a, area)
                        || !insideTopLeft(edgeC, a, b, area)) {
                    continue;
                }
                double weightA = edgeA / area;
                double weightB = edgeB / area;
                double weightC = 1.0 - weightA - weightB;
                double reciprocalDepth = weightA / a.depth() + weightB / b.depth() + weightC / c.depth();
                if (!(reciprocalDepth > 0.0) || !Double.isFinite(reciprocalDepth)) {
                    continue;
                }
                double perspectiveA = weightA / a.depth() / reciprocalDepth;
                double perspectiveB = weightB / b.depth() / reciprocalDepth;
                double perspectiveC = weightC / c.depth() / reciprocalDepth;
                double sourceA = perspectiveA * a.sourceA()
                        + perspectiveB * b.sourceA()
                        + perspectiveC * c.sourceA();
                double sourceB = perspectiveA * a.sourceB()
                        + perspectiveB * b.sourceB()
                        + perspectiveC * c.sourceB();
                double sourceC = perspectiveA * a.sourceC()
                        + perspectiveB * b.sourceC()
                        + perspectiveC * c.sourceC();
                float candidateDepth = (float) (1.0 / reciprocalDepth);
                int pixel = y * width + x;
                int sampledAlbedo = shading == null
                        ? semantic.sampleAlbedo(vertexA, vertexB, vertexC, sourceA, sourceB, sourceC)
                        : semantic.sampleForwardColor(
                                vertexA, vertexB, vertexC, sourceA, sourceB, sourceC,
                                interpolate(sphericalDistances, vertexA, vertexB, vertexC, sourceA, sourceB, sourceC),
                                interpolate(cylindricalDistances, vertexA, vertexB, vertexC, sourceA, sourceB, sourceC),
                                shading);
                if (((sampledAlbedo >>> 24) & 0xff) < semantic.alphaCutoffByte()) {
                    continue;
                }
                consumer.accept(pixel, candidateDepth, quad, semantic, sampledAlbedo);
            }
        }
    }

    private static double interpolate(
            double[] values,
            int vertexA,
            int vertexB,
            int vertexC,
            double weightA,
            double weightB,
            double weightC
    ) {
        return values[vertexA] * weightA + values[vertexB] * weightB + values[vertexC] * weightC;
    }

    private static int blendTranslucent(int source, int destination) {
        int sourceAlpha = source >>> 24 & 0xff;
        int inverseAlpha = 255 - sourceAlpha;
        int result = 0;
        for (int channel = 0; channel < 3; channel++) {
            int shift = channel * 8;
            int sourceValue = source >>> shift & 0xff;
            int destinationValue = destination >>> shift & 0xff;
            int value = (sourceValue * sourceAlpha + destinationValue * inverseAlpha + 127) / 255;
            result |= value << shift;
        }
        int destinationAlpha = destination >>> 24 & 0xff;
        int outputAlpha = sourceAlpha + (destinationAlpha * inverseAlpha + 127) / 255;
        return result | Math.min(255, outputAlpha) << 24;
    }

    private static List<ClipVertex> clipNearPlane(
            ClipVertex a,
            ClipVertex b,
            ClipVertex c,
            double nearPlane
    ) {
        List<ClipVertex> input = List.of(a, b, c);
        List<ClipVertex> output = new ArrayList<>(4);
        ClipVertex previous = input.getLast();
        boolean previousInside = previous.depth() >= nearPlane;
        for (ClipVertex current : input) {
            boolean currentInside = current.depth() >= nearPlane;
            if (currentInside != previousInside) {
                double distance = current.depth() - previous.depth();
                double amount = (nearPlane - previous.depth()) / distance;
                output.add(previous.interpolate(current, amount, nearPlane));
            }
            if (currentInside) {
                output.add(current);
            }
            previous = current;
            previousInside = currentInside;
        }
        return output;
    }

    private static double edge(double ax, double ay, double bx, double by, double px, double py) {
        return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
    }

    private static boolean insideTopLeft(double edge, RasterVertex start, RasterVertex end, double area) {
        double oriented = area > 0.0 ? edge : -edge;
        if (oriented > 1.0e-9) {
            return true;
        }
        if (oriented < -1.0e-9) {
            return false;
        }
        return area > 0.0 ? topLeft(start, end) : topLeft(end, start);
    }

    private static boolean topLeft(RasterVertex start, RasterVertex end) {
        double deltaY = end.y() - start.y();
        double deltaX = end.x() - start.x();
        return deltaY < 0.0 || (deltaY == 0.0 && deltaX > 0.0);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    record QuadSemantic(
            int voxelTypeId,
            int layer,
            int[] uv16,
            int[] vertexTintRgba8,
            int[] lightCoords,
            TextureSampler texture,
            int alphaCutoffByte,
            int emissiveRgba8
    ) {
        QuadSemantic {
            if (voxelTypeId < 0) {
                throw new IllegalArgumentException("voxelTypeId must be a known vanilla state");
            }
            if (layer < 0 || layer > 2) {
                throw new IllegalArgumentException("layer must identify solid, cutout, or translucent terrain");
            }
            Objects.requireNonNull(uv16, "uv16");
            Objects.requireNonNull(vertexTintRgba8, "vertexTintRgba8");
            Objects.requireNonNull(lightCoords, "lightCoords");
            Objects.requireNonNull(texture, "texture");
            if (uv16.length != 8 || vertexTintRgba8.length != 4 || lightCoords.length != 4) {
                throw new IllegalArgumentException("quad semantic must contain four UV and tint values");
            }
            if (alphaCutoffByte < 0 || alphaCutoffByte > 255) {
                throw new IllegalArgumentException("alpha cutoff must be in [0, 255]");
            }
            uv16 = uv16.clone();
            vertexTintRgba8 = vertexTintRgba8.clone();
            lightCoords = lightCoords.clone();
        }

        @Override
        public int[] uv16() {
            return uv16.clone();
        }

        @Override
        public int[] vertexTintRgba8() {
            return vertexTintRgba8.clone();
        }

        @Override
        public int[] lightCoords() {
            return lightCoords.clone();
        }

        int sampleAlbedo(int vertexA, int vertexB, int vertexC, double weightA, double weightB, double weightC) {
            double u = interpolateUv(vertexA, vertexB, vertexC, 0, weightA, weightB, weightC);
            double v = interpolateUv(vertexA, vertexB, vertexC, 1, weightA, weightB, weightC);
            int texel = texture.sample(u, v);
            int tint = interpolateRgba8(new int[]{
                    vertexTintRgba8[vertexA],
                    vertexTintRgba8[vertexB],
                    vertexTintRgba8[vertexC]
            }, weightA, weightB, weightC);
            return multiplyRgba8(texel, tint);
        }

        int sampleForwardColor(
                int vertexA,
                int vertexB,
                int vertexC,
                double weightA,
                double weightB,
                double weightC,
                double sphericalDistance,
                double cylindricalDistance,
                ForwardShading shading
        ) {
            double u = interpolateUv(vertexA, vertexB, vertexC, 0, weightA, weightB, weightC);
            double v = interpolateUv(vertexA, vertexB, vertexC, 1, weightA, weightB, weightC);
            int texel = texture.sample(u, v);
            int[] shadedVertices = {
                    multiplyRgba8(vertexTintRgba8[vertexA], shading.lightmap(lightCoords[vertexA])),
                    multiplyRgba8(vertexTintRgba8[vertexB], shading.lightmap(lightCoords[vertexB])),
                    multiplyRgba8(vertexTintRgba8[vertexC], shading.lightmap(lightCoords[vertexC]))
            };
            int color = multiplyRgba8(texel, interpolateRgba8(shadedVertices, weightA, weightB, weightC));
            color = shading.applyChunkVisibility(color);
            return shading.applyFog(color, sphericalDistance, cylindricalDistance);
        }

        private double interpolateUv(
                int vertexA,
                int vertexB,
                int vertexC,
                int component,
                double weightA,
                double weightB,
                double weightC
        ) {
            return (uv16[vertexA * 2 + component] / 65535.0) * weightA
                    + (uv16[vertexB * 2 + component] / 65535.0) * weightB
                    + (uv16[vertexC * 2 + component] / 65535.0) * weightC;
        }

        private static int interpolateRgba8(int[] values, double a, double b, double c) {
            int result = 0;
            for (int shift = 0; shift < 32; shift += 8) {
                int component = clamp((int) Math.round(
                        ((values[0] >>> shift) & 0xff) * a
                                + ((values[1] >>> shift) & 0xff) * b
                                + ((values[2] >>> shift) & 0xff) * c), 0, 255);
                result |= component << shift;
            }
            return result;
        }

        private static int multiplyRgba8(int left, int right) {
            int result = 0;
            for (int shift = 0; shift < 32; shift += 8) {
                int component = (((left >>> shift) & 0xff) * ((right >>> shift) & 0xff) + 127) / 255;
                result |= component << shift;
            }
            return result;
        }
    }

    @FunctionalInterface
    interface TextureSampler {
        int sample(double atlasU, double atlasV);
    }

    record ForwardShading(
            int[] lightmapRgba8,
            double chunkVisibility,
            double fogRed,
            double fogGreen,
            double fogBlue,
            double fogAlpha,
            double environmentalStart,
            double environmentalEnd,
            double renderDistanceStart,
            double renderDistanceEnd
    ) {
        ForwardShading {
            lightmapRgba8 = Objects.requireNonNull(lightmapRgba8, "lightmapRgba8").clone();
            if (lightmapRgba8.length != VanillaLightmapLut.ENTRY_COUNT) {
                throw new IllegalArgumentException("forward shading requires a 16x16 lightmap LUT");
            }
            requireUnit(chunkVisibility, "chunkVisibility");
            requireUnit(fogRed, "fogRed");
            requireUnit(fogGreen, "fogGreen");
            requireUnit(fogBlue, "fogBlue");
            requireUnit(fogAlpha, "fogAlpha");
            requireDistance(environmentalStart, "environmentalStart");
            requireDistance(environmentalEnd, "environmentalEnd");
            requireDistance(renderDistanceStart, "renderDistanceStart");
            requireDistance(renderDistanceEnd, "renderDistanceEnd");
        }

        @Override
        public int[] lightmapRgba8() {
            return lightmapRgba8.clone();
        }

        int lightmap(int lightCoords) {
            // sample_lightmap.glsl addresses texel centers with UV2 / 256 + 0.5 / 16.
            // Smooth AO coordinates therefore land between LUT texels and require linear filtering.
            double block = clamp(lightCoords & 0xff, 0, 240) / 16.0;
            double sky = clamp(lightCoords >>> 16 & 0xff, 0, 240) / 16.0;
            int block0 = (int) Math.floor(block);
            int sky0 = (int) Math.floor(sky);
            int block1 = Math.min(block0 + 1, 15);
            int sky1 = Math.min(sky0 + 1, 15);
            double blockFraction = block - block0;
            double skyFraction = sky - sky0;
            int c00 = lightmapRgba8[VanillaLightmapLut.index(sky0, block0)];
            int c10 = lightmapRgba8[VanillaLightmapLut.index(sky1, block0)];
            int c01 = lightmapRgba8[VanillaLightmapLut.index(sky0, block1)];
            int c11 = lightmapRgba8[VanillaLightmapLut.index(sky1, block1)];
            return bilinearRgba8(c00, c10, c01, c11, skyFraction, blockFraction);
        }

        private static int bilinearRgba8(
                int c00,
                int c10,
                int c01,
                int c11,
                double x,
                double y
        ) {
            int result = 0;
            for (int shift = 0; shift < 32; shift += 8) {
                double lower = ((c00 >>> shift) & 0xff) * (1.0 - x)
                        + ((c10 >>> shift) & 0xff) * x;
                double upper = ((c01 >>> shift) & 0xff) * (1.0 - x)
                        + ((c11 >>> shift) & 0xff) * x;
                int component = clamp((int) Math.round(lower * (1.0 - y) + upper * y), 0, 255);
                result |= component << shift;
            }
            return result;
        }

        private int applyChunkVisibility(int rgba8) {
            int sourceAlpha = rgba8 >>> 24 & 0xff;
            int fadedAlpha = clamp((int) Math.round(sourceAlpha * fogAlpha), 0, 255);
            int mixedAlpha = clamp((int) Math.round(
                    fadedAlpha * (1.0 - chunkVisibility) + sourceAlpha * chunkVisibility
            ), 0, 255);
            int result = mixedAlpha << 24;
            int[] fog = {quantize(fogRed), quantize(fogGreen), quantize(fogBlue)};
            for (int channel = 0; channel < 3; channel++) {
                int source = rgba8 >>> (channel * 8) & 0xff;
                int value = clamp((int) Math.round(fog[channel] * (1.0 - chunkVisibility)
                        + source * chunkVisibility), 0, 255);
                result |= value << (channel * 8);
            }
            return result;
        }

        private int applyFog(int rgba8, double sphericalDistance, double cylindricalDistance) {
            double fog = Math.max(
                    linearFog(sphericalDistance, environmentalStart, environmentalEnd),
                    linearFog(cylindricalDistance, renderDistanceStart, renderDistanceEnd));
            double amount = fog * fogAlpha;
            int result = rgba8 & 0xff00_0000;
            double[] fogColor = {fogRed, fogGreen, fogBlue};
            for (int channel = 0; channel < 3; channel++) {
                double source = (rgba8 >>> (channel * 8) & 0xff) / 255.0;
                result |= quantize(source * (1.0 - amount) + fogColor[channel] * amount) << (channel * 8);
            }
            return result;
        }

        private static double linearFog(double distance, double start, double end) {
            if (distance <= start) return 0.0;
            if (distance >= end) return 1.0;
            return (distance - start) / (end - start);
        }

        private static int quantize(double value) {
            return clamp((int) Math.round(Math.max(0.0, Math.min(1.0, value)) * 255.0), 0, 255);
        }

        private static void requireUnit(double value, String name) {
            if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
                throw new IllegalArgumentException(name + " must be finite in [0, 1]");
            }
        }

        private static void requireDistance(double value, String name) {
            if (!Double.isFinite(value) || value < 0.0) {
                throw new IllegalArgumentException(name + " must be finite and non-negative");
            }
        }
    }

    record Camera(
            double x, double y, double z,
            double forwardX, double forwardY, double forwardZ,
            double rightX, double rightY, double rightZ,
            double upX, double upY, double upZ,
            double verticalFovRadians,
            double nearPlane
    ) {
        Camera {
            if (!allFinite(x, y, z, forwardX, forwardY, forwardZ, rightX, rightY, rightZ, upX, upY, upZ)
                    || !Double.isFinite(verticalFovRadians) || verticalFovRadians <= 0.0 || verticalFovRadians >= Math.PI
                    || !Double.isFinite(nearPlane) || nearPlane <= 0.0) {
                throw new IllegalArgumentException("invalid camera projection");
            }
            requireUnit(forwardX, forwardY, forwardZ, "forward");
            requireUnit(rightX, rightY, rightZ, "right");
            requireUnit(upX, upY, upZ, "up");
            requireOrthogonal(forwardX, forwardY, forwardZ, rightX, rightY, rightZ);
            requireOrthogonal(forwardX, forwardY, forwardZ, upX, upY, upZ);
            requireOrthogonal(rightX, rightY, rightZ, upX, upY, upZ);
        }

        private CameraVertex transform(double worldX, double worldY, double worldZ) {
            double dx = worldX - x;
            double dy = worldY - y;
            double dz = worldZ - z;
            double depth = dx * forwardX + dy * forwardY + dz * forwardZ;
            double horizontal = dx * rightX + dy * rightY + dz * rightZ;
            double vertical = dx * upX + dy * upY + dz * upZ;
            double sphericalDistance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double cylindricalDistance = Math.max(Math.sqrt(dx * dx + dz * dz), Math.abs(dy));
            return new CameraVertex(horizontal, vertical, depth, sphericalDistance, cylindricalDistance);
        }

        private RasterVertex project(ClipVertex vertex, int width, int height) {
            double verticalScale = 1.0 / Math.tan(verticalFovRadians * 0.5);
            double horizontalScale = verticalScale / ((double) width / height);
            double ndcX = vertex.horizontal() / vertex.depth() * horizontalScale;
            double ndcY = vertex.vertical() / vertex.depth() * verticalScale;
            return new RasterVertex(
                    (ndcX * 0.5 + 0.5) * width,
                    (0.5 - ndcY * 0.5) * height,
                    vertex.depth(),
                    vertex.sourceA(),
                    vertex.sourceB(),
                    vertex.sourceC()
            );
        }

        private static boolean allFinite(double... values) {
            for (double value : values) {
                if (!Double.isFinite(value)) {
                    return false;
                }
            }
            return true;
        }

        private static void requireUnit(double x, double y, double z, String name) {
            double lengthSquared = x * x + y * y + z * z;
            if (Math.abs(lengthSquared - 1.0) > 1.0e-6) {
                throw new IllegalArgumentException("camera " + name + " vector must be normalized");
            }
        }

        private static void requireOrthogonal(
                double ax, double ay, double az,
                double bx, double by, double bz
        ) {
            if (Math.abs(ax * bx + ay * by + az * bz) > 1.0e-6) {
                throw new IllegalArgumentException("camera basis vectors must be orthogonal");
            }
        }
    }

    private record CameraVertex(
            double horizontal,
            double vertical,
            double depth,
            double sphericalDistance,
            double cylindricalDistance
    ) {
    }

    @FunctionalInterface
    private interface FragmentConsumer {
        void accept(int pixel, float depth, SectionRenderTrace.Quad quad, QuadSemantic semantic, int sampledAlbedo);
    }

    private record ForwardFragment(float depth, int rgba8) {
    }

    private record RasterVertex(
            double x,
            double y,
            double depth,
            double sourceA,
            double sourceB,
            double sourceC
    ) {
    }

    private record ClipVertex(
            double horizontal,
            double vertical,
            double depth,
            double sourceA,
            double sourceB,
            double sourceC
    ) {
        private ClipVertex interpolate(ClipVertex other, double amount, double clippedDepth) {
            return new ClipVertex(
                    lerp(horizontal, other.horizontal, amount),
                    lerp(vertical, other.vertical, amount),
                    clippedDepth,
                    lerp(sourceA, other.sourceA, amount),
                    lerp(sourceB, other.sourceB, amount),
                    lerp(sourceC, other.sourceC, amount)
            );
        }

        private static double lerp(double start, double end, double amount) {
            return start + (end - start) * amount;
        }
    }
}
