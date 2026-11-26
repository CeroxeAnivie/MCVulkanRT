package top.ceroxe.mcvulkanrt.bridge;

import java.io.IOException;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Solid-surface roughness. The independent liquid renderer does not use this data. */
public final class SurfaceRoughness {
    public static final boolean ENABLED=OptionalLightingSignals.DIRECTIONAL_SPECULAR!=null;
    public static final float UNSPECIFIED = .72f;

    private SurfaceRoughness() {}

    public static float fallback(Identifier texture) {
        if (texture == null) return UNSPECIFIED;
        String path = texture.getPath();
        if (!path.startsWith("textures/block/") || !path.endsWith(".png")) return UNSPECIFIED;
        String name = path.substring(path.lastIndexOf('/') + 1, path.length() - 4);
        // Dry substrate defaults for sprites without a resource-pack material map.
        // Resolve once per atlas sprite, including variants and modded textures.
        if (name.contains("glass") || name.equals("ice") || name.endsWith("_ice")) return .18f;
        if (name.equals("iron_block") || name.equals("gold_block") || name.equals("netherite_block")) return .30f;
        if (name.contains("glazed_terracotta") || name.startsWith("polished_")
                || name.startsWith("smooth_") || name.contains("quartz_block")) return .36f;
        if (name.contains("copper") && !name.contains("ore") && !name.contains("raw_")) return .43f;
        if (name.contains("leaves")) return .78f;
        if (name.contains("moss") || name.contains("dirt") || name.contains("grass")
                || name.contains("gravel") || name.endsWith("sand") || name.contains("_powder")
                || name.contains("wool") || name.startsWith("cobble")) return .93f;
        if (name.contains("bricks") || name.contains("tiles") || name.endsWith("_concrete")) return .49f;
        return UNSPECIFIED;
    }

    public record Sample(float factor, TextureAsset texture, AnimatedMap animation) {
        Sample(float factor,TextureAsset texture){this(factor,texture,null);}
    }

    static final class AnimatedMap {
        private final SpriteAnimation clock;
        private final int width,height,sheetWidth;
        private final long textureId;
        private final byte[] green,rgba;
        private final SpritePixelWriter.Pixels pixels=this::pixel;
        private long revision=Long.MIN_VALUE;
        private TextureAsset pending;

        AnimatedMap(SpriteAnimation clock,int width,int height,int sheetWidth,long textureId,byte[] green){
            this.clock=clock;this.width=width;this.height=height;this.sheetWidth=sheetWidth;
            this.textureId=textureId;this.green=green;
            rgba=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        }
        private int pixel(int x,int y){return 0xff000000|Byte.toUnsignedInt(green[y*sheetWidth+x])<<8;}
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
        float fallback = fallback(baseTexture);
        if(!ENABLED||baseTexture==null)return new Sample(fallback,null);
        var specularTexture=specularTexture(baseTexture);
        if(specularTexture==null)return new Sample(fallback,null);
        var resource = resources.getResource(specularTexture);
        if (resource.isEmpty()) return new Sample(fallback, null);
        try (var stream = resource.get().open(); var image = NativeImage.read(stream)) {
            if (image.getWidth() != width || image.getHeight() != height) {
                int sheetWidth=image.getWidth(),sheetHeight=image.getHeight();
                if(clock==null||sheetWidth%width!=0||sheetWidth/width!=clock.columns()||sheetHeight%height!=0)
                    return new Sample(fallback,null);
                int frames=Math.multiplyExact(clock.columns(),sheetHeight/height);
                for(int frame:clock.frames())if(frame<0||frame>=frames)return new Sample(fallback,null);
                byte first=roughnessByte(image,0,0);
                byte[] green=null;
                for(int y=0;y<sheetHeight;y++)for(int x=0;x<sheetWidth;x++){
                    byte value=roughnessByte(image,x,y);
                    if(green==null){
                        if(value==first)continue;
                        green=new byte[Math.multiplyExact(sheetWidth,sheetHeight)];
                        java.util.Arrays.fill(green,first);
                    }
                    green[y*sheetWidth+x]=value;
                }
                return green==null?new Sample(Byte.toUnsignedInt(first)/255f,null)
                    :new Sample(1f,null,new AnimatedMap(clock,width,height,sheetWidth,textureId,green));
            }
            int first = (image.getPixel(0, 0) >>> 16) & 255;
            byte[] rgba = null;
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                int red = (image.getPixel(x, y) >>> 16) & 255;
                if (rgba == null) {
                    if (red == first) continue;
                    rgba = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
                    for (int i = 0; i < rgba.length; i += 4) {
                        rgba[i + 1] = (byte)(255 - first);
                        rgba[i + 3] = (byte)255;
                    }
                }
                rgba[(y * width + x) * 4 + 1] = (byte)(255 - red);
            }
            // LabPBR R stores perceptual smoothness. The API G channel stores perceptual
            // roughness; the BRDF, not the importer, squares it to get microfacet alpha.
            if (rgba == null) return new Sample((255 - first) / 255f, null);
            return new Sample(1f,texture(textureId,width,height,rgba));
        } catch (IOException failure) {
            MCVulkanRTClient.LOG.warn("Ignoring invalid roughness texture for {}", baseTexture, failure);
            return new Sample(fallback, null);
        }
    }
    private static byte roughnessByte(NativeImage image,int x,int y){return (byte)(255-((image.getPixel(x,y)>>>16)&255));}
    private static TextureAsset texture(long id,int width,int height,byte[] rgba){
        return TextureAsset.builder(id,width,height).pixelsRgba8(rgba)
            .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
            .colorSpace(TextureAsset.ColorSpace.LINEAR).build();
    }
}
