package top.ceroxe.mcvulkanrt.bridge;

import java.io.IOException;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Solid-surface roughness. The independent liquid renderer does not use this data. */
public final class SurfaceRoughness {
    public static final float UNSPECIFIED = .72f;

    private SurfaceRoughness() {}

    public static float fallback(Identifier texture) {
        if (texture == null || !texture.getNamespace().equals("minecraft")) return UNSPECIFIED;
        String path = texture.getPath();
        var family=SurfaceFamily.texture(texture);
        return family==SurfaceFamily.FROZEN?FrozenSurface.forName(path.substring(15,path.length()-4)).roughness:family.roughness;
    }

    public static float metallic(Identifier texture){
        return SurfaceFamily.texture(texture).metal;
    }

    public record Sample(float factor,float metal,TextureAsset texture,AnimatedMap animation) {}

    static Sample defaults(Identifier texture){return new Sample(fallback(texture),metallic(texture),null,null);}

    static final class AnimatedMap {
        private final SpriteAnimation clock;
        private final int width,height,sheetWidth;
        private final long textureId;
        private final short[] channels;
        private final byte[] rgba;
        private final SpritePixelWriter.Pixels pixels=this::pixel;
        private long revision=Long.MIN_VALUE;
        private TextureAsset pending;

        AnimatedMap(SpriteAnimation clock,int width,int height,int sheetWidth,long textureId,short[] channels){
            this.clock=clock;this.width=width;this.height=height;this.sheetWidth=sheetWidth;
            this.textureId=textureId;this.channels=channels;
            rgba=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        }
        private int pixel(int x,int y){return 0xff000000|Short.toUnsignedInt(channels[y*sheetWidth+x]);}
        TextureAsset update(){
            long now=clock.revision();
            if(now!=revision){
                if(clock.writeRgba(pixels,width,height,true,rgba)) pending=texture(textureId,width,height,rgba);
                revision=now;
            }
            return pending;
        }
        void accepted(){pending=null;}
    }

    public static Identifier spriteTexture(Identifier sprite) {
        return sprite.withPath(path -> "textures/" + path + ".png");
    }

    public static Identifier specularTexture(Identifier baseTexture) {
        String path = baseTexture.getPath();
        return path.endsWith(".png") ? baseTexture.withPath(path.substring(0,path.length()-4)+"_s.png") : null;
    }

    public static Sample read(ResourceManager resources, Identifier baseTexture, int width, int height, long textureId, SpriteAnimation clock) {
        var fallback=defaults(baseTexture);
        if(baseTexture==null)return fallback;
        var specularTexture=specularTexture(baseTexture);
        if(specularTexture==null)return fallback;
        var resource = resources.getResource(specularTexture);
        if (resource.isEmpty()) return fallback;
        try (var stream = resource.get().open(); var image = NativeImage.read(stream)) {
            if (image.getWidth() != width || image.getHeight() != height) {
                int sheetWidth=image.getWidth(),sheetHeight=image.getHeight();
                if(clock==null||sheetWidth%width!=0||sheetWidth/width!=clock.columns()||sheetHeight%height!=0)
                    return fallback;
                int frames=Math.multiplyExact(clock.columns(),sheetHeight/height);
                for(int frame:clock.frames())if(frame<0||frame>=frames)return fallback;
                short first=surfaceChannels(image.getPixel(0,0));
                short[] channels=null;
                for(int y=0;y<sheetHeight;y++)for(int x=0;x<sheetWidth;x++){
                    short value=surfaceChannels(image.getPixel(x,y));
                    if(channels==null){
                        if(value==first)continue;
                        channels=new short[Math.multiplyExact(sheetWidth,sheetHeight)];
                        java.util.Arrays.fill(channels,first);
                    }
                    channels[y*sheetWidth+x]=value;
                }
                return channels==null?uniform(first):new Sample(1,1,null,new AnimatedMap(clock,width,height,sheetWidth,textureId,channels));
            }
            short first=surfaceChannels(image.getPixel(0,0));
            byte[] rgba = null;
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                short value=surfaceChannels(image.getPixel(x,y));
                if (rgba == null) {
                    if (value == first) continue;
                    rgba = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
                    for (int i = 0; i < rgba.length; i += 4) {
                        rgba[i + 1]=(byte)(first>>8);rgba[i+2]=(byte)first;
                        rgba[i + 3] = (byte)255;
                    }
                }
                int i=(y*width+x)*4;rgba[i+1]=(byte)(value>>8);rgba[i+2]=(byte)value;
            }
            // LabPBR R stores perceptual smoothness. The API G channel stores perceptual
            // roughness; the BRDF, not the importer, squares it to get microfacet alpha.
            if (rgba == null) return uniform(first);
            return new Sample(1,1,texture(textureId,width,height,rgba),null);
        } catch (IOException failure) {
            MCVulkanRTClient.LOG.warn("Ignoring invalid roughness texture for {}", baseTexture, failure);
            return fallback;
        }
    }
    // LabPBR reserves green 230..255 for conductors. Keep the authored albedo for their tint.
    static short surfaceChannels(int argb){return (short)(((255-(argb>>>16&255))<<8)|((argb>>>8&255)>=230?255:0));}
    private static Sample uniform(short channels){return new Sample((channels>>>8&255)/255f,(channels&255)/255f,null,null);}
    private static TextureAsset texture(long id,int width,int height,byte[] rgba){
        return TextureAsset.builder(id,width,height).pixelsRgba8(rgba)
            .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
            .colorSpace(TextureAsset.ColorSpace.LINEAR).build();
    }
}
