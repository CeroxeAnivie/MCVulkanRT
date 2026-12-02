package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL43C;

/** Same-coordinate level-zero snapshots between single-layer liquid targets. */
final class LiquidTargetCopy {
    static void copy(CommandEncoder encoder, GpuTexture source, GpuTexture destination, int width, int height) {
        copy(encoder,source,destination,0,0,width,height);
    }

    static void copy(CommandEncoder encoder, GpuTexture source, GpuTexture destination, int x,int y,int width,int height) {
        if (source instanceof GlTexture from && destination instanceof GlTexture to
                && from.getFormat() == to.getFormat() && !from.getFormat().hasStencilAspect()
                && from.getDepthOrLayers() == 1 && to.getDepthOrLayers() == 1
                && ((from.usage() | to.usage()) & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) == 0
                && x>=0 && y>=0 && width>0 && height>0
                && width<=Math.min(from.getWidth(0),to.getWidth(0))-x && height<=Math.min(from.getHeight(0),to.getHeight(0))-y
                && !from.isClosed() && !to.isClosed() && from.glId() != to.glId()
                && GL.getCapabilities().glCopyImageSubData != 0) {
            GL43C.glCopyImageSubData(from.glId(), GL11C.GL_TEXTURE_2D, 0, x, y, 0,
                    to.glId(), GL11C.GL_TEXTURE_2D, 0, x, y, 0, width, height, 1);
            return;
        }
        if(x!=0 || y!=0 || width!=source.getWidth(0) || height!=source.getHeight(0)) {
            // The 26.2 GL blit fallback treats width/height as end coordinates. A full
            // copy supplies the same required pixels on backends without image copy.
            encoder.copyTextureToTexture(source,destination,0,0,0,0,0,source.getWidth(0),source.getHeight(0));
        } else encoder.copyTextureToTexture(source,destination,0,0,0,0,0,width,height);
    }

    private LiquidTargetCopy() {}
}
