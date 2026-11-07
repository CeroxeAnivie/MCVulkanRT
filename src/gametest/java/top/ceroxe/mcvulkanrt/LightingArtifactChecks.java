package top.ceroxe.mcvulkanrt;

import java.nio.file.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Same-camera lighting isolation. Test-only raw GPU readback is not a production path. */
final class LightingArtifactChecks {
    private LightingArtifactChecks() {}
    static void run(ClientGameTestContext context) {
        run(context,"valley");
    }
    static void run(ClientGameTestContext context,String scene) {
        Path[] shots=new Path[5];
        String[] modes={"native","full","reference","direct","indirect"};
        try {
            for(int i=0;i<modes.length;i++) {
                String mode=modes[i];
                System.setProperty("mcvulkanrt.disabled",Boolean.toString(i==0));
                System.setProperty("mcvulkanrt.referenceTraversal",Boolean.toString(i==2));
                System.setProperty("mcvulkanrt.lightingDiagnostic",mode);
                long before=TerrainRenderer.deliveredFrames();
                context.waitFor(client->RenderStatus.current().mode()==(mode.equals("native")?RenderStatus.Mode.DISABLED:RenderStatus.Mode.ACTIVE)
                        && (mode.equals("native") || TerrainRenderer.deliveredFrames()>before+5),600);
                shots[i]=context.takeScreenshot("lighting-isolation-"+scene+"-"+mode);
                if(i>0) context.runOnClient(client->dumpMask(scene+"-"+mode));
            }
            var nativeImage=ImageIO.read(shots[0].toFile());
            for(int i=1;i<modes.length;i++) {
                var image=ImageIO.read(shots[i].toFile());long clipped=0;
                for(int y=image.getHeight()/4;y<image.getHeight()-20;y++) for(int x=10;x<image.getWidth()-10;x++) {
                    int a=nativeImage.getRGB(x,y),b=image.getRGB(x,y);
                    if(min(b)>=250 && max(a)<225) clipped++;
                }
                MCVulkanRTClient.LOG.info("LIGHTING_ISOLATION_RESULT: scene={}, mode={}, newClippedPixels={}, screenshot={}",scene,modes[i],clipped,shots[i]);
                if(i==3 && clipped>10) throw new AssertionError("Static direct light introduces clipped white terrain: "+clipped);
            }
        } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
        finally {
            System.clearProperty("mcvulkanrt.referenceTraversal");System.clearProperty("mcvulkanrt.lightingDiagnostic");
            System.setProperty("mcvulkanrt.disabled","false");
        }
    }
    private static int min(int p) {return Math.min((p>>>16)&255,Math.min((p>>>8)&255,p&255));}
    private static int max(int p) {return Math.max((p>>>16)&255,Math.max((p>>>8)&255,p&255));}
    private static void dumpMask(String mode) {
        try {
            var sink=top.ceroxe.mcvulkanrt.bridge.TerrainBridge.class.getDeclaredField("sink");sink.setAccessible(true);
            var presenter=TerrainRenderer.class.getDeclaredField("presenter");presenter.setAccessible(true);
            var mask=top.ceroxe.mcvulkanrt.bridge.NativeLightingPresenter.class.getDeclaredField("gain");mask.setAccessible(true);
            var texture=(com.mojang.blaze3d.opengl.GlTexture)mask.get(presenter.get(sink.get(null)));
            int width=texture.getWidth(0),height=texture.getHeight(0);
            var bytes=org.lwjgl.system.MemoryUtil.memAlloc(width*height*4);
            int[] names={org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT,org.lwjgl.opengl.GL11.GL_PACK_ROW_LENGTH,
                    org.lwjgl.opengl.GL11.GL_PACK_SKIP_PIXELS,org.lwjgl.opengl.GL11.GL_PACK_SKIP_ROWS};
            int[] previous=new int[names.length];
            for(int i=0;i<names.length;i++) {previous[i]=org.lwjgl.opengl.GL11.glGetInteger(names[i]);org.lwjgl.opengl.GL11.glPixelStorei(names[i],i==0?1:0);}
            try {
                org.lwjgl.opengl.GL45.glGetTextureImage(texture.glId(),0,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE,bytes);
                var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
                for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
                    int offset=(y*width+x)*4;
                    image.setRGB(x,y,0xff000000 | Byte.toUnsignedInt(bytes.get(offset))<<16
                            | Byte.toUnsignedInt(bytes.get(offset+1))<<8 | Byte.toUnsignedInt(bytes.get(offset+2)));
                }
                Path output=Path.of("screenshots","lighting-mask-"+mode+".png");ImageIO.write(image,"PNG",output.toFile());
            } finally {
                for(int i=0;i<names.length;i++) org.lwjgl.opengl.GL11.glPixelStorei(names[i],previous[i]);
                org.lwjgl.system.MemoryUtil.memFree(bytes);
            }
        } catch(ReflectiveOperationException|java.io.IOException failure) {throw new IllegalStateException(failure);}
    }
}
