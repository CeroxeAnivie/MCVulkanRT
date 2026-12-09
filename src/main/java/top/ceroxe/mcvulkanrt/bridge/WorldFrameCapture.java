package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.textures.GpuTexture;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** One render-thread request captures one base frame; ordinary play never reads pixels back. */
public final class WorldFrameCapture {
    private static Path pending, active, awaitingDisplay;
    private WorldFrameCapture() {}
    public static void request(Path directory) { pending = directory; }
    static void begin() { active = pending; pending = null; awaitingDisplay = null; }
    public static void end() { active = null; }
    public static void display(com.mojang.blaze3d.textures.GpuTextureView color) {
        if (awaitingDisplay == null) return;
        var directory=awaitingDisplay;
        awaitingDisplay=null;
        DielectricProbe.writeImage(directory,"14-display-input",color.texture());
    }
    static void scene(String stage) {
        if (active == null) return;
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        texture(stage,target.getColorTexture());
        if (stage.equals("01-opaque-raster") || stage.equals("13-world-final")) {
            DielectricProbe.writePlane(active,stage+"-depth",target.getDepthTexture(),true);
            if(stage.equals("13-world-final"))awaitingDisplay=active;
            if(stage.equals("01-opaque-raster")) {
                var c=TerrainBridge.cameraFrame();
                try { java.nio.file.Files.writeString(active.resolve("camera.json"),"{\"sequence\":"+c.sequence+",\"viewToWorld\":"+java.util.Arrays.toString(c.cameraToWorld())+",\"projection\":"+java.util.Arrays.toString(c.projection())+"}"); }
                catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
            }
        }
    }
    static void texture(String stage, GpuTexture texture) {
        if (active != null && texture != null) DielectricProbe.writeImage(active, stage, texture);
    }
    static void signal(String stage, GpuTexture texture) {
        if (active != null && texture != null) DielectricProbe.writePlane(active,stage,texture,false);
    }
}
