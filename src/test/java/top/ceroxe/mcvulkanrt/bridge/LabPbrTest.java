package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.*;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.api.*;

class LabPbrTest {
    @TempDir Path dir;
    private static final Identifier BASE=Identifier.fromNamespaceAndPath("other","textures/custom/panel.png");
    private static final PackLocationInfo LOCATION=new PackLocationInfo("lab",Component.literal("lab"),PackSource.DEFAULT,Optional.empty());
    private MultiPackResourceManager packs(){return new MultiPackResourceManager(PackType.CLIENT_RESOURCES,List.of(new PathPackResources(LOCATION,dir)));}
    private Path png(String suffix,int width,int... pixels)throws Exception{
        var file=dir.resolve("assets/other/textures/custom/panel"+suffix+".png");Files.createDirectories(file.getParent());
        var image=new BufferedImage(width,pixels.length/width,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,width,image.getHeight(),pixels,0,width);ImageIO.write(image,"png",file.toFile());return file;
    }
    @Test void discreteCodesSurviveAndRoughnessIsNotSquaredTwice(){
        for(int code=0;code<256;code++){
            int packed=SurfaceRoughness.orm(0xff990000|code<<8|code);
            assertEquals(code,packed>>>24);assertEquals(code,packed>>>16&255);
            assertEquals(102,packed>>>8&255);assertEquals(code>=230?255:0,packed&255);
        }
        int a=0xff00e640,b=0x02ffedff;
        assertEquals(0xff40e640,LabPbr.mix(a,b,64,true));assertEquals(0x02bfedff,LabPbr.mix(a,b,192,true));
        assertEquals(0xff000000,SurfaceRoughness.emission(-1,255));
        assertEquals(0xff000000,SurfaceRoughness.emission(-1,0));
        assertEquals(0xff808080,SurfaceRoughness.emission(-1,127));
        assertEquals(0xff373737,SurfaceRoughness.emission(0xff808080,254));
    }
    @Test void mipReductionKeepsDominantClassesSeparate(){
        var pixels=java.nio.ByteBuffer.allocate(16);
        pixels.putInt(0x00e640ff).putInt(0x0ae74100).putInt(0x14e74302).putInt(0x1ee74504).flip();
        LabPbrAtlas.reduce(pixels,2,2,true);
        assertEquals(4,pixels.remaining());assertEquals(0x0fe74302,pixels.getInt());
        assertEquals(15,LabPbr.reduceCode(1,10,230,20,231));
        assertEquals(255,LabPbr.reduceCode(3,255,255,0,254));
    }
    @Test void normalOnlyRescalesAndSurvivesBrokenSpecular()throws Exception{
        png("_n",1,0x1180abbc);Files.writeString(dir.resolve("assets/other/textures/custom/panel_s.png"),"not an image");
        try(var packs=packs()){
            var m=SurfaceRoughness.read(packs,BASE,2,1,40,null);
            assertNotNull(m.normal());assertNull(m.texture());assertNull(m.emissive());
            assertArrayEquals(new byte[]{-128,-85,-68,17,-128,-85,-68,17},bytes(m.normal()));
            var mat=m.apply(MaterialAsset.builder(1)).build();assertEquals(41,mat.normalTextureId());
            assertTrue(mat.labPbr());assertEquals(mat,mat.toBuilder().build());assertNotEquals(mat,mat.toBuilder().labPbr(false).build());
        }
    }
    @Test void uniformSpecHasIndependentEmissionAndNormal()throws Exception{
        png("",3,-1,-1,-1);png("_n",1,0x1180abbc);png("_s",3,0xff22e841,0x7f22e841,0xfe22e841);
        try(var packs=packs()){
            var m=SurfaceRoughness.read(packs,BASE,3,1,10,null);assertNull(m.texture());
            assertEquals(0,m.emissive().rgba8().get(0));assertEquals(128,m.emissive().rgba8().get(4)&255);assertEquals(255,m.emissive().rgba8().get(8)&255);
            var mat=m.apply(MaterialAsset.builder(1)).build();assertEquals(10,mat.metallicRoughnessTextureId());assertEquals(11,mat.normalTextureId());assertEquals(12,mat.emissiveTextureId());
            var tx=SceneTransaction.builder(1);assertTrue(m.publish(tx));m.accepted();assertFalse(m.publish(SceneTransaction.builder(2)));
        }
    }
    @Test void independentClockHonorsReorderedFramesAndDurations()throws Exception{
        var file=png("_s",2,0xff00e640,0xffff0a41);
        Files.writeString(Path.of(file+".mcmeta"),"""
            {"animation":{"width":1,"height":1,"frames":[{"index":1,"time":2},0]}}
            """);
        try(var packs=packs()){
            var m=SurfaceRoughness.read(packs,BASE,1,1,15,null);assertTrue(m.animated());
            assertArrayEquals(new byte[]{10,0,0,65},bytes(m.texture()));m.accepted();m.update(1);assertNull(m.texture());
            m.update(2);assertArrayEquals(new byte[]{-26,-1,-1,64},bytes(m.texture()));m.accepted();m.update(3);assertEquals(10,m.texture().rgba8().get(0));
        }
    }
    private static byte[] bytes(TextureAsset texture){var b=texture.rgba8();byte[] out=new byte[b.remaining()];b.get(out);return out;}
    @Test void rgbAnimationHasNoHeightOrAutomaticGreenFlip()throws Exception{
        for(int w:new int[]{16,63,128,256,512}){
            var rgb=new BufferedImage(w*2,w,BufferedImage.TYPE_INT_RGB);
            for(int y=0;y<w;y++)for(int x=0;x<w;x++)
                rgb.setRGB(x,y,((80+y*96/w)<<16)|((80+x*96/w)<<8)|173);
            var file=png("_n",1,-1);ImageIO.write(rgb,"png",file.toFile());
            Files.writeString(Path.of(file+".mcmeta"),"{\"animation\":{\"width\":"+w+",\"height\":"+w+"}}");
            try(var resources=packs()){
                var sheet=LabPbr.sidecar(resources,BASE,w,w,null,false,null);
                assertArrayEquals(rgb.getRGB(0,0,2*w,w,null,0,2*w),sheet.data);
                var bytes=new byte[w*w*4];
                assertEquals(0,sheet.writeNormal(bytes,w,w,sheet.state(0)));
                assertEquals(0,sheet.writeNormal(bytes,w,w,sheet.state(1)));
            }
        }
    }
    @Test void atlasRegionUsesPhysicalSourceUnlessOverriddenPerChannel()throws Exception{
        var alias=Identifier.fromNamespaceAndPath("other","textures/block/crop.png");
        var region=new net.minecraft.client.renderer.texture.atlas.sources.Unstitcher.Region(alias,1,0,1,1);
        var source=new MaterialSource(BASE,region,2,1);
        png("_n",2,0x1180abbc,0x428011e2);png("_s",2,0x00000000,0xff116422);
        var dest=dir.resolve("assets/other/textures/block/crop_s.png");Files.createDirectories(dest.getParent());
        Files.copy(png("_override",1,0xff88e7ff),dest);
        try(var resources=packs()){
            assertArrayEquals(new int[]{0x428011e2},LabPbr.sidecar(resources,alias,1,1,null,false,source).data);
            assertArrayEquals(new int[]{0xff88e7ff},LabPbr.sidecar(resources,alias,1,1,null,true,source).data);
        }
    }
    @Test void authoredNormalAndHeightAreNotReorientedEvenWhenSlopesDisagree()throws Exception{
        int[] field=new int[64];
        for(int y=0;y<8;y++)for(int x=0;x<8;x++)field[y*8+x]=((200+y*6)<<24)|0x8060c3;
        png("_n",8,field);
        try(var resources=packs()){
            var sheet=LabPbr.sidecar(resources,BASE,8,8,null,false,null);
            assertArrayEquals(field,sheet.data);
            var rgba=new byte[256];assertEquals(55,sheet.writeNormal(rgba,8,8,0));
            assertArrayEquals(bytes(SurfaceRoughness.read(resources,BASE,8,8,40,null).normal()),rgba);
        }
    }
    @Test void heightBoundFollowsActualAnimationFrameAndCrop()throws Exception{
        int[] p=new int[32];Arrays.fill(p,0xff8080ff);p[7]=0x808080ff;
        var file=png("_n",8,p);
        Files.writeString(Path.of(file+".mcmeta"),"{\"animation\":{\"width\":4,\"height\":4}}");
        try(var resources=packs()){
            var sheet=LabPbr.sidecar(resources,BASE,4,4,null,false,null);
            var buf=new byte[64];
            assertEquals(0,sheet.writeNormal(buf,4,4,sheet.state(0)));
            assertEquals(127,sheet.writeNormal(buf,4,4,sheet.state(1)));
            assertEquals(0,sheet.writeNormal(buf,4,4,sheet.state(2)));
            var crop=new MaterialSource(BASE,new net.minecraft.client.renderer.texture.atlas.sources.Unstitcher.Region(BASE,0,0,4,4),8,4);
            var region=LabPbr.sidecar(resources,BASE.withPath("textures/part.png"),4,4,null,false,crop);
            assertEquals(0,region.writeNormal(buf,4,4,0));
        }
    }
    @Test void rgbAndOpaqueRgbaHaveIdenticalUnmodifiedNormalsForRayTracing()throws Exception{
        int[] p=new int[256];
        for(int i=0;i<p.length;i++)p[i]=0xff0080ff|((i%16<8?176:80)<<16);
        var file=png("_n",16,p);
        try(var packs=packs()){
            var rgba=LabPbr.load(packs,BASE.withPath("textures/custom/panel_n.png"),16,16,null,false);
            assertArrayEquals(p,rgba.data);
        }
        var rgb=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);rgb.setRGB(0,0,16,16,p,0,16);
        ImageIO.write(rgb,"png",file.toFile());
        try(var packs=packs()){
            var mapped=SurfaceRoughness.read(packs,BASE,16,16,20,null);
            var n=bytes(mapped.normal());
            for(int i=0;i<p.length;i++){
                assertEquals(p[i]>>16&255,n[4*i]&255);assertEquals(255,n[4*i+3]&255);
            }
        }
    }
    @Test void packOverridingMetalWithNoSpecDoesNotInheritVanillaFinish()throws Exception{
        var id=Identifier.fromNamespaceAndPath("minecraft","textures/block/gold_block.png");
        var gold=dir.resolve("assets/minecraft/textures/block/gold_block.png");
        Files.createDirectories(gold.getParent());Files.copy(png("",1,-1),gold);
        try(var resources=packs()){
            var plain=SurfaceRoughness.read(resources,id,1,1,40,null);
            assertFalse(plain.mapped());assertEquals(0f,plain.metal());assertEquals(SurfaceRoughness.UNSPECIFIED,plain.factor());
            Files.copy(png("_n",1,0xff9080ff),gold.resolveSibling("gold_block_n.png"));
            var normal=SurfaceRoughness.read(resources,id,1,1,40,null);
            assertNotNull(normal.normal());assertEquals(0f,normal.metal());assertEquals(SurfaceRoughness.UNSPECIFIED,normal.factor());
        }
    }
    @Test @EnabledIfEnvironmentVariable(named="LABPBR_PACKS",matches=".+")
    void installedPacksUseNativeResourceManager()throws Exception{
        int archives=0,mapped=0,images=0;
        try(var paths=Files.list(Path.of(System.getenv("LABPBR_PACKS")))){
            for(Path path:paths.filter(p->p.toString().endsWith(".zip")).toList()){
                archives++;var sampled=new HashSet<String>();
                try(var zip=new ZipFile(path.toFile());var resources=new MultiPackResourceManager(PackType.CLIENT_RESOURCES,List.of(new FilePackResources.FileResourcesSupplier(path).openPrimary(LOCATION)))){
                    for(var entry:Collections.list(zip.entries())){
                        String n=entry.getName();if(!n.startsWith("assets/")||!(n.endsWith("_n.png")||n.endsWith("_s.png")))continue;
                        String[] parts=n.split("/",4);if(parts.length<4)continue;
                        String kind=parts[2]+"/"+parts[3].split("/")[0]+n.substring(n.length()-6)+(zip.getEntry(n+".mcmeta")!=null);
                        if(!sampled.add(kind))continue;
                        var id=Identifier.fromNamespaceAndPath(parts[1],parts[2]+"/"+parts[3].substring(0,parts[3].length()-6)+".png");
                        var sample=SurfaceRoughness.read(resources,id,32,32,10,null);
                        assertTrue(sample.mapped(),path.getFileName()+" "+n);images++;
                    }
                }
                if(!sampled.isEmpty())mapped++;
            }
        }
        System.out.printf("LabPBR: %d archives, %d with maps, %d sampled material sets%n",archives,mapped,images);assertTrue(images>0);
    }
}
