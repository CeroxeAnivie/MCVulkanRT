package top.ceroxe.mcvulkanrt.oracle;

import java.util.List;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

/** Pure CPU projection, clipping, and perspective-interpolation contracts. */
public final class HeadlessVanillaSemanticRasterizerSelfTest {
    private static final int WIDTH = 64;
    private static final int HEIGHT = 64;
    private static final int MATERIAL_ID = 42;

    private HeadlessVanillaSemanticRasterizerSelfTest() {
    }

    public static void main(String[] args) {
        interpolatesSlantedUvInPerspective();
        clipsRatherThanDropsNearPlaneCrossing();
        compositesTranslucentBackToFrontIndependentOfInputOrder();
        rejectsTranslucencyBehindOpaqueDepth();
        appliesTranslucentAlphaCutoffBeforeBlending();
        appliesLightmapBeforePerspectiveColorInterpolation();
        distinguishesVertexLightmapProductsFromInterpolatedLightmap();
        samplesSmoothLightmapCoordinatesBetweenTexels();
        appliesFogAlphaDuringChunkVisibilityMix();
        appliesVanillaFogFromInterpolatedVertexDistances();
        projectsNonzeroSectionKeyInWorldSpace();
        rejectsInvalidCameraBasis();
    }

    private static void interpolatesSlantedUvInPerspective() {
        SectionRenderTrace trace = trace(new int[]{
                -1024, -1024, 1024,
                1024, -1024, 4096,
                1024, 1024, 4096,
                -1024, 1024, 1024
        });
        RtGBufferSnapshot frame = rasterize(trace, 0.1);
        int pixel = (HEIGHT / 2) * WIDTH + WIDTH / 2;
        require(frame.materialIds()[pixel] == MATERIAL_ID, "slanted quad must cover the center pixel");
        int sampledU = frame.albedoRgba8()[pixel] & 0xff;
        require(sampledU >= 120 && sampledU <= 145,
                "perspective-correct U must remain near 0.51, actual byte=" + sampledU);
        require(frame.depth()[pixel] > 2.3f && frame.depth()[pixel] < 2.8f,
                "reciprocal-depth interpolation must reconstruct camera-space depth");
    }

    private static void clipsRatherThanDropsNearPlaneCrossing() {
        SectionRenderTrace trace = trace(new int[]{
                -256, -256, 256,
                512, -512, 1024,
                512, 512, 1024,
                -256, 256, 256
        });
        RtGBufferSnapshot frame = rasterize(trace, 0.5);
        int covered = 0;
        for (int materialId : frame.materialIds()) {
            if (materialId == MATERIAL_ID) {
                covered++;
            }
        }
        require(covered > 100, "near-plane crossing must retain the clipped visible polygon");
        for (float depth : frame.depth()) {
            require(!Float.isFinite(depth) || depth >= 0.5f,
                    "clipped raster depth must never cross in front of the near plane");
        }
    }

    private static void rejectsInvalidCameraBasis() {
        try {
            new HeadlessVanillaSemanticRasterizer.Camera(
                    0.0, 0.0, 0.0,
                    0.0, 0.0, 1.0,
                    1.0, 0.0, 0.0,
                    1.0, 0.0, 0.0,
                    Math.toRadians(90.0), 0.1
            );
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("non-orthogonal camera basis must be rejected before rasterization");
    }

    private static void compositesTranslucentBackToFrontIndependentOfInputOrder() {
        SectionRenderTrace.Quad near = plane(2, 2);
        SectionRenderTrace.Quad far = plane(3, 2);
        HeadlessVanillaSemanticRasterizer.QuadSemantic red = constantSemantic(2, 0x8000_00ff, 26);
        HeadlessVanillaSemanticRasterizer.QuadSemantic blue = constantSemantic(2, 0x80ff_0000, 26);
        ForwardColorSnapshot nearFirst = forward(List.of(near, far), List.of(red, blue), 0xff00_0000);
        ForwardColorSnapshot farFirst = forward(List.of(far, near), List.of(blue, red), 0xff00_0000);
        int pixel = samplePixel(nearFirst);
        require(pixel == samplePixel(farFirst), "translucent compositing must not depend on producer quad order");
        require(pixel == 0xff40_0080,
                "Vanilla translucent factors must produce near-red over far-blue over opaque black");
    }

    private static void rejectsTranslucencyBehindOpaqueDepth() {
        SectionRenderTrace.Quad opaque = plane(2, 0);
        SectionRenderTrace.Quad behind = plane(3, 2);
        ForwardColorSnapshot frame = forward(
                List.of(behind, opaque),
                List.of(constantSemantic(2, 0x80ff_0000, 26), constantSemantic(0, 0xff00_ff00, 0)),
                0xff00_0000
        );
        require(samplePixel(frame) == 0xff00_ff00,
                "translucent fragments behind opaque depth must not alter final color");
    }

    private static void appliesTranslucentAlphaCutoffBeforeBlending() {
        ForwardColorSnapshot frame = forward(
                List.of(plane(2, 2)),
                List.of(constantSemantic(2, 0x1900_00ff, 26)),
                0xff20_1008
        );
        require(samplePixel(frame) == 0xff20_1008,
                "terrain alpha below 0.1 cutoff must be discarded before blending");
    }

    private static void appliesLightmapBeforePerspectiveColorInterpolation() {
        int[] lightmap = filledLightmap(0xff00_0000);
        lightmap[VanillaLightmapLut.index(15, 0)] = 0xff00_00ff;
        HeadlessVanillaSemanticRasterizer.QuadSemantic semantic = new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                MATERIAL_ID,
                0,
                new int[8],
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[]{0x00f0_0000, 0x00f0_0000, 0x00f0_0000, 0x00f0_0000},
                (u, v) -> 0xffff_ffff,
                0,
                0
        );
        ForwardColorSnapshot frame = forward(
                List.of(plane(2, 0)),
                List.of(semantic),
                0xff00_0000,
                shading(lightmap, 1.0, 0.0, 100.0, 0.0, 100.0)
        );
        require(samplePixel(frame) == 0xff00_00ff,
                "forward shading must multiply Vanilla UV2 lightmap before fragment interpolation");
    }

    private static void samplesSmoothLightmapCoordinatesBetweenTexels() {
        int[] lightmap = filledLightmap(0xff00_0000);
        lightmap[VanillaLightmapLut.index(1, 0)] = 0xff00_0040;
        lightmap[VanillaLightmapLut.index(2, 0)] = 0xff00_0080;
        lightmap[VanillaLightmapLut.index(1, 1)] = 0xff00_00c0;
        lightmap[VanillaLightmapLut.index(2, 1)] = 0xff00_00ff;
        var shading = shading(lightmap, 1.0, 0.0, 100.0, 0.0, 100.0);
        int sampled = shading.lightmap(0x0018_0008); // sky=24 and block=8: half way on both axes.
        require(Math.abs((sampled & 0xff) - 160) <= 1,
                "smooth UV2 must bilinearly sample the four neighboring lightmap texels: 0x"
                        + Integer.toHexString(sampled));
    }

    private static void distinguishesVertexLightmapProductsFromInterpolatedLightmap() {
        int[] lightmap = filledLightmap(0xff00_0000);
        // Only the three triangle corners are bright. An implementation that first
        // interpolates UV2 would sample the dark interior instead of averaging these
        // three already-sampled vertex products.
        lightmap[VanillaLightmapLut.index(0, 15)] = 0xff00_00ff;
        lightmap[VanillaLightmapLut.index(15, 0)] = 0xff00_ff00;
        HeadlessVanillaSemanticRasterizer.QuadSemantic semantic =
                new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                        MATERIAL_ID,
                        0,
                        new int[8],
                        new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                        new int[]{0x0000_0000, 0x0000_00f0, 0x00f0_0000, 0x0000_0000},
                        (u, v) -> 0xffff_ffff,
                        0,
                        0
                );
        int color = semantic.sampleForwardColor(
                0, 1, 2,
                1.0 / 3.0, 1.0 / 3.0, 1.0 / 3.0,
                2.0, 2.0,
                shading(lightmap, 1.0, 0.0, 100.0, 100.0, 100.0)
        );
        require((color & 0xff) == 85 && (color >>> 8 & 0xff) == 85,
                "Vanilla parity must interpolate three sampled lightmap products, not one interpolated UV2 sample: 0x"
                        + Integer.toHexString(color));
    }

    private static void appliesVanillaFogFromInterpolatedVertexDistances() {
        int[] lightmap = filledLightmap(0xffff_ffff);
        HeadlessVanillaSemanticRasterizer.QuadSemantic semantic = constantSemantic(0, 0xff00_00ff, 0);
        ForwardColorSnapshot frame = forward(
                List.of(plane(2, 0)),
                List.of(semantic),
                0xff00_0000,
                shading(lightmap, 1.0, 1.0, 100.0, 100.0, 4.0)
        );
        int color = samplePixel(frame);
        int red = color & 0xff;
        int blue = color >>> 16 & 0xff;
        double fogAmount = Math.sqrt(5.0) / 4.0;
        int expectedRed = (int) Math.round(255.0 * (1.0 - fogAmount));
        int expectedBlue = (int) Math.round(255.0 * fogAmount);
        require(Math.abs(red - expectedRed) <= 1 && Math.abs(blue - expectedBlue) <= 1,
                "fog must use perspective-interpolated vertex distance and preserve alpha: 0x"
                        + Integer.toHexString(color));
    }

    private static void appliesFogAlphaDuringChunkVisibilityMix() {
        int[] lightmap = filledLightmap(0xffff_ffff);
        HeadlessVanillaSemanticRasterizer.ForwardShading shading = new HeadlessVanillaSemanticRasterizer.ForwardShading(
                lightmap,
                0.0,
                0.0,
                0.0,
                1.0,
                0.25,
                100.0,
                100.0,
                100.0,
                100.0
        );
        ForwardColorSnapshot frame = forward(
                List.of(plane(2, 0)),
                List.of(constantSemantic(0, 0x8000_00ff, 0)),
                0xff00_0000,
                shading
        );
        int color = samplePixel(frame);
        require((color >>> 24 & 0xff) == 32 && (color >>> 16 & 0xff) == 255,
                "ChunkVisibility must multiply source alpha by FogColor.a before the cutoff: 0x"
                        + Integer.toHexString(color));
    }

    private static void projectsNonzeroSectionKeyInWorldSpace() {
        SectionRenderTrace trace = new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                new SectionKey(1, 0, 0),
                1L,
                List.of(plane(2, 0))
        );
        HeadlessVanillaSemanticRasterizer.Camera worldCamera = new HeadlessVanillaSemanticRasterizer.Camera(
                16.0, 0.0, 0.0,
                0.0, 0.0, 1.0,
                1.0, 0.0, 0.0,
                0.0, 1.0, 0.0,
                Math.toRadians(90.0), 0.1
        );
        ForwardColorSnapshot frame = HeadlessVanillaSemanticRasterizer.rasterizeForwardColor(
                trace,
                List.of(constantSemantic(0, 0xff00_ff00, 0)),
                worldCamera,
                WIDTH,
                HEIGHT,
                1L,
                0xff00_0000
        );
        require(samplePixel(frame) == 0xff00_ff00,
                "section-local vertices must be translated by nonzero SectionKey origin");
    }

    private static int[] filledLightmap(int rgba8) {
        int[] lightmap = new int[VanillaLightmapLut.ENTRY_COUNT];
        java.util.Arrays.fill(lightmap, rgba8);
        return lightmap;
    }

    private static HeadlessVanillaSemanticRasterizer.ForwardShading shading(
            int[] lightmap,
            double chunkVisibility,
            double fogAlpha,
            double environmentalStart,
            double environmentalEnd,
            double renderEnd
    ) {
        return new HeadlessVanillaSemanticRasterizer.ForwardShading(
                lightmap,
                chunkVisibility,
                0.0,
                0.0,
                1.0,
                fogAlpha,
                environmentalStart,
                environmentalEnd,
                0.0,
                renderEnd
        );
    }

    private static ForwardColorSnapshot forward(
            List<SectionRenderTrace.Quad> quads,
            List<HeadlessVanillaSemanticRasterizer.QuadSemantic> semantics,
            int clear
    ) {
        return forward(quads, semantics, clear, null);
    }

    private static ForwardColorSnapshot forward(
            List<SectionRenderTrace.Quad> quads,
            List<HeadlessVanillaSemanticRasterizer.QuadSemantic> semantics,
            int clear,
            HeadlessVanillaSemanticRasterizer.ForwardShading shading
    ) {
        return HeadlessVanillaSemanticRasterizer.rasterizeForwardColor(
                new SectionRenderTrace(
                        SectionRenderTrace.FORMAT_VERSION,
                        SectionRenderTrace.Source.VANILLA_COMPILED,
                        new SectionKey(0, 0, 0),
                        1L,
                        quads
                ),
                semantics,
                camera(0.1),
                WIDTH,
                HEIGHT,
                1L,
                clear,
                shading
        );
    }

    private static HeadlessVanillaSemanticRasterizer.QuadSemantic constantSemantic(
            int layer,
            int rgba8,
            int alphaCutoff
    ) {
        return new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                MATERIAL_ID,
                layer,
                new int[8],
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[4],
                (u, v) -> rgba8,
                alphaCutoff,
                0
        );
    }

    private static SectionRenderTrace.Quad plane(int depth, int layer) {
        int z = depth * 1024;
        return new SectionRenderTrace.Quad(
                layer,
                MATERIAL_ID,
                0,
                0,
                new int[]{
                        -1024, -1024, z,
                        1024, -1024, z,
                        1024, 1024, z,
                        -1024, 1024, z
                },
                new int[8],
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[4]
        );
    }

    private static int samplePixel(ForwardColorSnapshot frame) {
        return frame.rgba8()[(HEIGHT / 2) * WIDTH + WIDTH / 2];
    }

    private static RtGBufferSnapshot rasterize(SectionRenderTrace trace, double nearPlane) {
        HeadlessVanillaSemanticRasterizer.QuadSemantic semantic =
                new HeadlessVanillaSemanticRasterizer.QuadSemantic(
                        MATERIAL_ID,
                        0,
                        new int[]{0, 0, 65535, 0, 65535, 65535, 0, 65535},
                        new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                        new int[4],
                        (u, v) -> 0xff00_0000 | clamp((int) Math.round(u * 255.0), 0, 255),
                        0,
                        0
                );
        return HeadlessVanillaSemanticRasterizer.rasterize(
                trace,
                List.of(semantic),
                camera(nearPlane),
                WIDTH,
                HEIGHT,
                1L,
                0
        );
    }

    private static HeadlessVanillaSemanticRasterizer.Camera camera(double nearPlane) {
        return new HeadlessVanillaSemanticRasterizer.Camera(
                0.0, 0.0, 0.0,
                0.0, 0.0, 1.0,
                1.0, 0.0, 0.0,
                0.0, 1.0, 0.0,
                Math.toRadians(90.0), nearPlane
        );
    }

    private static SectionRenderTrace trace(int[] positions) {
        SectionRenderTrace.Quad quad = new SectionRenderTrace.Quad(
                0,
                MATERIAL_ID,
                0,
                0,
                positions,
                new int[]{0, 0, 65535, 0, 65535, 65535, 0, 65535},
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[4]
        );
        return new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.VANILLA_COMPILED,
                new SectionKey(0, 0, 0),
                1L,
                List.of(quad)
        );
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
