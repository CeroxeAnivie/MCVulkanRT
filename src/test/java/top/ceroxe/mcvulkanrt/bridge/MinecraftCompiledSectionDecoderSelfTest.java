package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.bridge.material.MinecraftMaterialAssetRegistry;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionFacts;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionTracker;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetIdAllocator;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTraceNormal;

import java.util.List;

/** Verifies strict Minecraft-quad conversion before renderer-api publication. */
public final class MinecraftCompiledSectionDecoderSelfTest {
    private MinecraftCompiledSectionDecoderSelfTest() {
    }

    public static void main(String[] args) {
        convertsCompleteQuadSemantics();
        rejectsUnknownTextureIdentity();
        preservesExplicitEmptySectionRemoval();
        System.out.println("MinecraftCompiledSectionDecoderSelfTest passed");
    }

    private static void convertsCompleteQuadSemantics() {
        SceneAssetIdAllocator ids = new SceneAssetIdAllocator();
        CompiledSectionTracker tracker = new CompiledSectionTracker(ids);
        CompiledSectionTracker.Ticket ticket = tracker.request(3, 4, -5);
        int[] positions = squarePositions();
        SectionRenderTrace trace = SectionRenderTrace.vanilla(
                new SectionKey(3, 4, -5),
                List.of(new SectionRenderTrace.Quad(
                        ChunkSectionLayer.CUTOUT.ordinal(),
                        1,
                        0,
                        0,
                        positions,
                        SectionTraceNormal.fromFixedPositions(positions),
                        new int[]{0, 0, 65535, 0, 65535, 65535, 0, 65535},
                        new int[]{0xff11_2233, 0xff44_5566, 0xff77_8899, 0xffaa_bbcc},
                        new int[]{0x00f0_00f0, 0x0080_0040, 0x0030_00c0, 0x0000_0000}
                ))
        );
        CompiledSectionFacts facts = new MinecraftCompiledSectionDecoder(
                new MinecraftMaterialAssetRegistry(ids)
        ).decode(ticket, trace);

        require(facts.vertexCount() == 4 && facts.triangleCount() == 2,
                "one canonical quad must become four vertices and two triangles");
        require(facts.positions()[3] == 1.0F && facts.textureCoordinates()[2] == 1.0F,
                "fixed positions and u16 texture coordinates must preserve their normalized endpoints");
        require(facts.vertexColorsRgba8()[0] == 0xff33_2211,
                "canonical ARGB vertex color must convert to renderer RGBA8 packing");
        require(facts.lightmapCoordinates()[0] == 1.0F
                        && facts.lightmapCoordinates()[1] == 1.0F
                        && Math.abs(facts.lightmapCoordinates()[2] - 128.0F / 240.0F) < 1.0e-6F
                        && Math.abs(facts.lightmapCoordinates()[3] - 64.0F / 240.0F) < 1.0e-6F,
                "smooth UV2 coordinates must preserve all eight AO bits");
        require(facts.materials().size() == 1
                        && facts.materials().get(0).blendMode() == MaterialAsset.BlendMode.MASKED
                        && facts.materials().get(0).shadingModel()
                            == MaterialAsset.ShadingModel.LIGHTMAP_MODULATED,
                "cutout layer must retain masked source-compatible shading semantics");
        require(facts.triangleMaterialIds()[0] == facts.triangleMaterialIds()[1],
                "both triangles from one quad must reference the same material");
    }

    private static void rejectsUnknownTextureIdentity() {
        SceneAssetIdAllocator ids = new SceneAssetIdAllocator();
        CompiledSectionTracker tracker = new CompiledSectionTracker(ids);
        CompiledSectionTracker.Ticket ticket = tracker.request(0, 0, 0);
        int[] positions = squarePositions();
        SectionRenderTrace trace = SectionRenderTrace.vanilla(
                new SectionKey(0, 0, 0),
                List.of(new SectionRenderTrace.Quad(
                        ChunkSectionLayer.SOLID.ordinal(), 1, SectionRenderTrace.UNKNOWN, 0,
                        positions, SectionTraceNormal.fromFixedPositions(positions),
                        new int[]{0, 0, 65535, 0, 65535, 65535, 0, 65535},
                        new int[]{-1, -1, -1, -1},
                        new int[]{0, 0, 0, 0}
                ))
        );
        expectFailure(
                () -> new MinecraftCompiledSectionDecoder(new MinecraftMaterialAssetRegistry(ids)).decode(ticket, trace),
                MinecraftCompiledSectionDecoder.IncompleteSectionException.class
        );
    }

    private static void preservesExplicitEmptySectionRemoval() {
        SceneAssetIdAllocator ids = new SceneAssetIdAllocator();
        CompiledSectionTracker tracker = new CompiledSectionTracker(ids);
        CompiledSectionTracker.Ticket ticket = tracker.request(8, 9, 10);
        CompiledSectionFacts facts = new MinecraftCompiledSectionDecoder(
                new MinecraftMaterialAssetRegistry(ids)
        ).decode(ticket, SectionRenderTrace.vanilla(new SectionKey(8, 9, 10), List.of()));
        require(!facts.hasGeometry() && facts.textures().isEmpty() && facts.materials().isEmpty(),
                "an empty successful compile must remain an explicit asset-free removal");
    }

    private static int[] squarePositions() {
        return new int[]{
                0, 0, 0,
                1024, 0, 0,
                1024, 1024, 0,
                0, 1024, 0
        };
    }

    private static void expectFailure(Runnable action, Class<? extends Throwable> type) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return;
            }
            throw new AssertionError("unexpected failure", failure);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
