package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;

public final class RendererSceneAuthoritySelfTest {
    private RendererSceneAuthoritySelfTest() {
    }

    public static void main(String[] args) {
        consumesTerrainResidencyRevisionOnce();
        excludesRetiredRasterKeysFromRendererDrawableAuthority();
        System.out.println("RendererSceneAuthoritySelfTest passed");
    }

    private static void consumesTerrainResidencyRevisionOnce() {
        SceneDatabase database = new SceneDatabase();
        RendererSceneAuthority authority = new RendererSceneAuthority(database);
        ChunkKey chunk = new ChunkKey(2, 3);
        SectionKey section = new SectionKey(2, 4, 3);
        TerrainResidencySnapshot residency = new TerrainResidencySnapshot(
                1L,
                Set.of(chunk),
                Set.of(section),
                Set.of(chunk),
                Set.of(),
                Set.of(section),
                Set.of()
        );
        require(authority.applyTerrainResidency(residency),
                "a new terrain residency revision must enter renderer authority");
        require(authority.hasUnpublishedTerrainResidency(),
                "a new residency revision must remain pending until an RT-owned publication");
        require(authority.observe(true, frameState(401L), List.of(), 1L).publish(),
                "the first post-takeover observation must publish renderer-owned geometry");
        require(!authority.hasUnpublishedTerrainResidency(),
                "a consumed residency revision must not be rebuilt by later raster callbacks");
        require(!authority.observe(true, frameState(402L), List.of(), 2L).publish(),
                "an unchanged residency revision must take the constant-time hold path");
    }

    private static void excludesRetiredRasterKeysFromRendererDrawableAuthority() {
        SectionKey residentRenderable = new SectionKey(4, 5, 6);
        SectionKey residentPending = new SectionKey(4, 6, 6);
        SectionKey retiredRasterDrawable = new SectionKey(5, 5, 6);
        List<SectionKey> stableCoverage = List.of(residentRenderable, residentPending);

        List<SectionKey> drawable = RendererSceneAuthority.drawableSectionsWithinCoverage(
                true,
                stableCoverage,
                List.of(retiredRasterDrawable),
                Set.of(residentRenderable, retiredRasterDrawable)
        );
        require(drawable.equals(List.of(residentRenderable)),
                "post-takeover drawable authority must use renderable stable coverage, not stale raster keys");
    }

    private static RendererFrameState frameState(long sequence) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                8.0D,
                72.0D,
                8.0D,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
