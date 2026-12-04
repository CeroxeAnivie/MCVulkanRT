package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode;
import top.ceroxe.rt.renderer.api.MaterialAsset.AlphaTestSource;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class PipelineMaterialTest {
    @Test void sharedModSpriteUsesTheSubmittedLayerAndKeepsItsAlpha() throws Exception {
        var name=Identifier.fromNamespaceAndPath("fixture","block/red_stained_glass");
        byte[] rgba={24,83,64,101};
        try(var atlas=new AtlasReader()) {
            var tile=AtlasTestAccess.stage(atlas,1200,1,rgba,rgba,name,null).left();
            var mask=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.CUTOUT);
            var blend=TerrainAttributePublicationTest.mesh(0,ChunkSectionLayer.TRANSLUCENT);
            var terrain=new TerrainFrame(1,true,List.of(mask.section(0,0,0,1),blend.section(16,0,0,1)));
            AtlasTestAccess.selectTerrain(atlas,terrain);
            var tx=SceneTransaction.builder(1);
            assertTrue(atlas.publish(tx));
            var update=tx.build().upserts();
            var masked=update.materials().stream().filter(m->m.id()==tile.terrainMaterial(true,false)).findFirst().orElseThrow();
            var blended=update.materials().stream().filter(m->m.id()==tile.terrainMaterial(false,true)).findFirst().orElseThrow();
            assertEquals(BlendMode.MASKED,masked.blendMode());
            assertEquals(.5f,masked.alphaCutoff());
            assertEquals(BlendMode.TRANSLUCENT,blended.blendMode());
            assertEquals(.1f,blended.alphaCutoff());
            assertEquals(AlphaTestSource.FRAGMENT,blended.alphaTestSource());
            assertEquals(0,blended.transmission());
            assertEquals(masked.baseColorTextureId(),blended.baseColorTextureId());
            assertEquals(1,update.textures().size());
            var pixels=new byte[4];update.textures().getFirst().rgba8().get(pixels);
            assertArrayEquals(rgba,pixels);
            atlas.accepted();
            assertFalse(atlas.publish(SceneTransaction.builder(2)));
        }
    }

    @Test void pipelineCacheRefreshesAtReloadAndExcludesAdditiveOverlays() {
        PipelineSurface.reload();
        var surface=PipelineSurface.of(RenderPipelines.ENTITY_CUTOUT);
        assertEquals(new PipelineSurface(BlendMode.MASKED,.1f,AlphaTestSource.COLOR_TEXTURE),surface);
        assertSame(surface,PipelineSurface.of(RenderPipelines.ENTITY_CUTOUT));
        assertEquals(BlendMode.OPAQUE,PipelineSurface.of(RenderPipelines.SOLID_BLOCK).mode());
        assertNull(PipelineSurface.of(RenderPipelines.LIGHTNING));
        PipelineSurface.reload();
        assertNotSame(surface,PipelineSurface.of(RenderPipelines.ENTITY_CUTOUT));
    }
}
