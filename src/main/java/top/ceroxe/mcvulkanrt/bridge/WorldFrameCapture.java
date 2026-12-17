package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.textures.GpuTexture;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** One render-thread request captures one base frame; ordinary play never reads pixels back. */
public final class WorldFrameCapture {
    private static final boolean PHOTON_ONLY = Boolean.getBoolean("mcvulkanrt.capturePhotonOnly");
    private static final boolean OPTICAL_COMPARISON = System.getProperty("mcvulkanrt.opticalMotionCapture") != null;
    // Top-left raster rectangle in the reference viewport supplied by the fixture.
    private static final int[] REGION = java.util.Arrays.stream(System.getProperty("mcvulkanrt.photonRegion", "").split(","))
            .filter(v -> !v.isEmpty()).mapToInt(Integer::parseInt).toArray();
    private static int glY(GpuTexture texture) { return texture.getHeight(0) - REGION[1] - REGION[3]; }
    private static Path pending, active, awaitingDisplay;
    private WorldFrameCapture() {}
    public static void request(Path directory) { pending = directory; }
    static void begin() { active = pending; pending = null; awaitingDisplay = null; }
    public static void end() { active = null; }
    public static void display(com.mojang.blaze3d.textures.GpuTextureView color) {
        if (awaitingDisplay == null) return;
        var directory=awaitingDisplay;
        awaitingDisplay=null;
        if(REGION.length==0)DielectricProbe.writeImage(directory,"14-display-input",color.texture());
        else DielectricProbe.writeImage(directory,"14-display-input",color.texture(),REGION[0],glY(color.texture()),REGION[2],REGION[3]);
    }
    static void scene(String stage) {
        if (active == null) return;
        if (PHOTON_ONLY && !stage.equals("01-opaque-raster") && !stage.equals("13-world-final")) return;
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (REGION.length!=0 && stage.equals("01-opaque-raster"))
            DielectricProbe.writePlane(active,stage+"-depth",target.getDepthTexture(),true,REGION[0],glY(target.getDepthTexture()),REGION[2],REGION[3]);
        texture(stage,target.getColorTexture());
        if (stage.equals("01-opaque-raster") || stage.equals("13-world-final")) {
            if (!PHOTON_ONLY && REGION.length==0) DielectricProbe.writePlane(active,stage+"-depth",target.getDepthTexture(),true);
            if(!PHOTON_ONLY && stage.equals("13-world-final")){
                if(REGION.length!=0)interfaceDepth(stage+"-depth",target.getDepthTexture());
                awaitingDisplay=active;
            }
            if(stage.equals("01-opaque-raster")) {
                var c=TerrainBridge.cameraFrame();
                try { java.nio.file.Files.createDirectories(active);
                    java.nio.file.Files.writeString(active.resolve("camera.json"),"{\"sequence\":"+c.sequence+",\"viewToWorld\":"+java.util.Arrays.toString(c.cameraToWorld())+",\"projection\":"+java.util.Arrays.toString(c.projection())+"}"); }
                catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
            }
        }
    }
    // The optical atlas is not a rectangle of display coordinates: preserve
    // its packed metadata and tail even when the raster stages are cropped.
    static void interfaceDepth(String stage, GpuTexture depth) {
        if(active==null || depth==null || PHOTON_ONLY)return;
        if(REGION.length==0)DielectricProbe.writePlane(active,stage,depth,true);
        else DielectricProbe.writePlane(active,stage,depth,true,REGION[0],glY(depth),REGION[2],REGION[3]);
    }
    static void texture(String stage, GpuTexture texture) {
        if (active!=null && texture!=null && REGION.length!=0) {
            if (stage.equals("13-world-final") || stage.equals("01-opaque-raster") || stage.equals("02-rt-light")
                    || (!PHOTON_ONLY && texture.getWidth(0)==TerrainBridge.cameraFrame().width
                        && texture.getHeight(0)==TerrainBridge.cameraFrame().height))
                DielectricProbe.writeImage(active,stage,texture,REGION[0],glY(texture),REGION[2],REGION[3]);
            return;
        }
        if (active != null && texture != null && (!PHOTON_ONLY || stage.equals("13-world-final"))) DielectricProbe.writeImage(active, stage, texture);
    }
    static boolean requested() { return active != null; }
    static boolean opticalComparison() { return OPTICAL_COMPARISON && active != null; }
    static void signal(String stage, GpuTexture texture) {
        if (active!=null && texture!=null && REGION.length!=0) {
             if (stage.equals("01a-direct-gain") || (!PHOTON_ONLY && (stage.startsWith("08b-") || stage.startsWith("08c-")))) DielectricProbe.writePlane(active,stage,texture,false);
             else if(stage.startsWith("01-opaque-raster-grass-"))DielectricProbe.writePlane(active,stage,texture,false);
            else if (stage.startsWith("01h-") || stage.startsWith("01i-") || stage.startsWith("01j-") || stage.startsWith("01m-") || stage.equals("02a-albedo-raw"))
                DielectricProbe.writePlane(active,stage,texture,false,REGION[0],glY(texture),REGION[2],REGION[3]);
            return;
        }
          if (active != null && texture != null && (!PHOTON_ONLY || stage.equals("01a-direct-gain"))) DielectricProbe.writePlane(active,stage,texture,false);
    }
}
