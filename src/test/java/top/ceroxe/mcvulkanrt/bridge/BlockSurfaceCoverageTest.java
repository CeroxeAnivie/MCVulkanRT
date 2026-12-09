package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;
import java.net.JarURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.*;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockSurfaceCoverageTest {
    @Test void everyBundledBlockTextureHasAnExplicitDecision() throws Exception {
        String dir="assets/minecraft/textures/block/";
        var anchor=getClass().getClassLoader().getResource(dir+"stone.png");assertNotNull(anchor);
        var conn=(JarURLConnection)anchor.openConnection();conn.setUseCaches(false);
        try(var jar=conn.getJarFile()){
            var names=jar.stream().map(e->e.getName()).filter(n->n.startsWith(dir)&&n.endsWith(".png"))
                    .map(n->n.substring(dir.length(),n.length()-4)).toList();
            assertTrue(names.size()>1000);
            assertEquals(List.of(),names.stream().filter(n->!SurfaceFamily.classified(n)).toList());
        }
    }
    @Test void macroFinishKeepsDedicatedPathsAndDisplacementWithinItsSprite(){
        for(String s:List.of("glass","water_still","azalea_side","snow","sea_lantern"))assertEquals(0,SurfaceFamily.block(s).rasterLayer(),s);
        assertNotEquals(SurfaceFamily.block("white_wool").rasterLayer(),SurfaceFamily.block("white_glazed_terracotta").rasterLayer());
        for(int layer:new int[]{231,235,243})for(int edge:new int[]{0,1,7,16,62})for(int height:new int[]{0,128,255}){
            int packed=DrySurfaceAtlas.surfaceDetail(layer,edge,height);
            assertEquals(Math.min(edge,15),packed>>4);assertEquals(height>>4,packed&15);
        }
        assertEquals(128,DrySurfaceAtlas.surfaceDetail(247,7,128));
    }
    @Test void onlyConductiveSurfacesAreMetallic(){
        for(String name:List.of("iron_block","gold_block","iron_bars","cut_copper"))assertTrue(SurfaceFamily.block(name).metal>.8f,name);
        assertTrue(SurfaceFamily.block("oxidized_copper").metal<SurfaceFamily.block("exposed_copper").metal);
        for(String name:List.of("gold_ore","powered_rail","golden_dandelion","diamond_block","glass","water_still","oak_planks","unknown"))
            assertEquals(0,SurfaceFamily.block(name).metal,name);
    }
    @Test void standaloneAndAtlasTexturesUseTheSameSubstrateWithoutMetallicOverlays(){
        for(String path:List.of("entity/equipment/humanoid/iron","entity/equipment/horse_body/gold","entity/bell/bell_body","item/iron_ingot"))
            assertEquals(SurfaceFamily.METAL,SurfaceFamily.texture(Identifier.withDefaultNamespace("textures/"+path+".png")));
        for(String path:List.of("item/iron_pickaxe","entity/copper_golem/copper_golem_eyes","entity/player/wide/steve","trims/entity/humanoid/sentry"))
            assertEquals(SurfaceFamily.COMPOSITE,SurfaceFamily.texture(Identifier.withDefaultNamespace("textures/"+path+".png")));
    }
    @Test void authoredMapCanRemoveMetalOrVaryOnlyItsMetalChannel(@TempDir Path dir)throws Exception {
        var path=dir.resolve("assets/minecraft/textures/block/gold_block_s.png");Files.createDirectories(path.getParent());
        var image=new BufferedImage(2,1,BufferedImage.TYPE_INT_ARGB);var id=Identifier.withDefaultNamespace("textures/block/gold_block.png");
        var location=new PackLocationInfo("test",Component.literal("test"),PackSource.DEFAULT,Optional.empty());
        for(boolean mixed:new boolean[]{false,true}){
            image.setRGB(0,0,0xff99e500);image.setRGB(1,0,mixed?0xff99e600:0xff99e500);ImageIO.write(image,"png",path.toFile());
            try(var resources=new MultiPackResourceManager(PackType.CLIENT_RESOURCES,List.of(new PathPackResources(location,dir)))){
                var sample=SurfaceRoughness.read(resources,id,2,1,15,null);
                if(!mixed){assertNull(sample.texture());assertEquals(0,sample.metal());assertEquals(0.4f,sample.factor(),.001f);}
                else {var bytes=sample.texture().rgba8();assertEquals(1,sample.metal());assertEquals(102,bytes.get(1)&255);
                    assertEquals(0,bytes.get(2)&255);assertEquals(255,bytes.get(6)&255);}
            }
        }
    }
}
