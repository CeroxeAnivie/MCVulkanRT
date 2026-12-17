package top.ceroxe.mcvulkanrt.lighting;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;

/** Native emission has no RGB field. Infer a documented chromaticity from authored texture highlights. */
public final class EmissionColors {
    private static final Map<Identifier, Integer> CACHE = new HashMap<>();
    private static final Map<net.minecraft.client.renderer.texture.SpriteContents,SpriteFrames> SPRITES=new java.util.WeakHashMap<>();
    private EmissionColors() {}
    public static int renderType(net.minecraft.client.renderer.rendertype.RenderType type) {
        var setup=((top.ceroxe.mcvulkanrt.mixin.RenderTypeAccess)type).mcvulkanrt$setup();
        var textures=((top.ceroxe.mcvulkanrt.mixin.RenderSetupAccess)(Object)setup).mcvulkanrt$textures();
        var texture=textures.get("Sampler0");
        return texture==null ? 0xffffff : texture(((top.ceroxe.mcvulkanrt.mixin.TextureBindingAccess)texture).mcvulkanrt$location());
    }
    public static int sprite(TextureAtlasSprite sprite) {
        if (sprite == null) return 0xffffff;
        var contents=sprite.contents();var access=(top.ceroxe.mcvulkanrt.bridge.SpritePixels)(Object)contents;
        int frame=access.mcvulkanrt$currentFrameIndex(),width=contents.width(),height=contents.height(),columns=access.mcvulkanrt$frameColumns();
        var cached=SPRITES.get(contents);
        if(cached==null||cached.width!=width||cached.height!=height||cached.columns!=columns){
            cached=new SpriteFrames(width,height,columns,Math.max(frame+1,32));SPRITES.put(contents,cached);
        } else if(cached.colors.length<=frame){
            cached.grow(frame+1);
        }
        int color=cached.colors[frame];
        if(color==-1){color=inferFrame(access.mcvulkanrt$image(),width,height,frame%columns*width,frame/columns*height);cached.colors[frame]=color;}
        return color;
    }
    private static final class SpriteFrames {
        final int width,height,columns;int[] colors;
        SpriteFrames(int width,int height,int columns,int count){this.width=width;this.height=height;this.columns=columns;colors=new int[Math.max(1,count)];java.util.Arrays.fill(colors,-1);}
        void grow(int size){int old=colors.length;colors=java.util.Arrays.copyOf(colors,Math.max(size,old*2));java.util.Arrays.fill(colors,old,colors.length,-1);}
    }
    public static int texture(Identifier texture) {
        return CACHE.computeIfAbsent(texture, EmissionColors::read);
    }
    private static int read(Identifier texture) {
        var resource = Minecraft.getInstance().getResourceManager().getResource(texture);
        if (resource.isEmpty()) {
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Emission texture unavailable: {}",texture);
            return 0xffffff;
        }
        try (var stream = resource.get().open(); var image = NativeImage.read(stream)) {
            return infer(image);
        } catch (java.io.IOException | IllegalArgumentException failure) {
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Could not infer emission color from {}",texture,failure);
            return 0xffffff;
        }
    }
    private static int infer(NativeImage image) {
            int peak = 0;
            // Sample the complete animation sheet once; do not read back a GPU atlas.
            int step = Math.max(1, Math.max(image.getWidth(), image.getHeight())/128);
            for (int y=0; y<image.getHeight(); y+=step) for(int x=0; x<image.getWidth(); x+=step) {
                int p=image.getPixel(x,y); if ((p>>>24)<64) continue;
                peak=Math.max(peak, Math.max((p>>>16)&255,Math.max((p>>>8)&255,p&255)));
            }
        double r=0,g=0,b=0;
            for (int y=0; y<image.getHeight(); y+=step) for(int x=0; x<image.getWidth(); x+=step) {
                int p=image.getPixel(x,y), a=p>>>24, red=(p>>>16)&255, green=(p>>>8)&255, blue=p&255;
                int max=Math.max(red,Math.max(green,blue));
                if(a<64 || max<peak*.7) continue;
                double weight=a/255.0 * max/255.0;
                r+=red*weight; g+=green*weight; b+=blue*weight;
            }
            double max=Math.max(r,Math.max(g,b));
            return max<=0 ? 0xffffff : ((int)Math.round(r/max*255)<<16)|((int)Math.round(g/max*255)<<8)|(int)Math.round(b/max*255);
    }
    private static int inferFrame(NativeImage image,int width,int height,int ox,int oy) {
        int peak=0,step=Math.max(1,Math.max(width,height)/64);
        for(int y=0;y<height;y+=step)for(int x=0;x<width;x+=step){int p=image.getPixel(ox+x,oy+y);if((p>>>24)>=64)peak=Math.max(peak,Math.max(p>>>16&255,Math.max(p>>>8&255,p&255)));}
        double r=0,g=0,b=0;
        for(int y=0;y<height;y+=step)for(int x=0;x<width;x+=step){int p=image.getPixel(ox+x,oy+y),a=p>>>24,red=p>>>16&255,green=p>>>8&255,blue=p&255,max=Math.max(red,Math.max(green,blue));if(a<64||max<peak*.7)continue;double w=a/255.0*max/255.0;r+=red*w;g+=green*w;b+=blue*w;}
        double max=Math.max(r,Math.max(g,b));return max<=0?0xffffff:((int)Math.round(r/max*255)<<16)|((int)Math.round(g/max*255)<<8)|(int)Math.round(b/max*255);
    }
    public static int tint(int rgb, float r, float g, float b) {
        return Math.round(((rgb>>>16)&255)*Math.clamp(r,0f,1f))<<16
                | Math.round(((rgb>>>8)&255)*Math.clamp(g,0f,1f))<<8
                | Math.round((rgb&255)*Math.clamp(b,0f,1f));
    }
    public static void clear() { CACHE.clear(); SPRITES.clear(); }
}
