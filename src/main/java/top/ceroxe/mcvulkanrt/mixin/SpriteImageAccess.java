package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.bridge.SpriteAnimation;
import top.ceroxe.mcvulkanrt.bridge.MaterialSource;

/** Borrow the already-decoded resource image; ownership stays entirely with Minecraft. */
@Mixin(SpriteContents.class)
public abstract class SpriteImageAccess implements top.ceroxe.mcvulkanrt.bridge.SpritePixels,top.ceroxe.mcvulkanrt.bridge.TerrainRoughness.Sprite,MaterialSource.Access {
    @Unique private MaterialSource mcvulkanrt$materialSource;
    public void mcvulkanrt$source(MaterialSource source){mcvulkanrt$materialSource=source;}
    public MaterialSource mcvulkanrt$source(){return mcvulkanrt$materialSource;}
    @Shadow @Final private NativeImage originalImage;
    @Shadow public abstract net.minecraft.resources.Identifier name();
    @Unique private volatile byte mcvulkanrt$roughnessKind=-1;
    @Override public byte mcvulkanrt$roughnessKind(){
        byte kind=mcvulkanrt$roughnessKind;
        if(kind<0){
            var base=top.ceroxe.mcvulkanrt.bridge.SurfaceRoughness.spriteTexture(name());
            var resources=net.minecraft.client.Minecraft.getInstance().getResourceManager();
            kind=(byte)(MaterialSource.mapped(resources,base,this)?2:
                top.ceroxe.mcvulkanrt.bridge.SurfaceRoughness.fallback(base)!=top.ceroxe.mcvulkanrt.bridge.SurfaceRoughness.UNSPECIFIED
                &&MaterialSource.vanilla(resources,base,this)?1:0);
            mcvulkanrt$roughnessKind=kind;
        }
        return kind;
    }
    @Unique private SpriteAnimation mcvulkanrt$animation;
    @Unique private top.ceroxe.mcvulkanrt.bridge.SpritePixelWriter.Pixels mcvulkanrt$source;
    public boolean mcvulkanrt$writeRgba(int width,int height,boolean rgb,byte[] destination) {
        if(mcvulkanrt$source==null)mcvulkanrt$source=originalImage::getPixel;
        return mcvulkanrt$animation==null
                ?top.ceroxe.mcvulkanrt.bridge.SpritePixelWriter.write(mcvulkanrt$source,width,height,0,0,1,0,rgb,destination)
                :mcvulkanrt$animation.writeRgba(mcvulkanrt$source,width,height,rgb,destination);
    }
    public NativeImage mcvulkanrt$image() { return originalImage; }
    public void mcvulkanrt$animation(SpriteAnimation animation) { mcvulkanrt$animation=animation; }
    public SpriteAnimation mcvulkanrt$animation() { return mcvulkanrt$animation; }
    public long mcvulkanrt$revision() { return mcvulkanrt$animation==null ? 0 : mcvulkanrt$animation.revision(); }
    public int mcvulkanrt$currentFrameIndex() { return mcvulkanrt$animation==null ? 0 : mcvulkanrt$animation.currentFrameIndex(); }
    public int mcvulkanrt$frameColumns() { return mcvulkanrt$animation==null ? 1 : mcvulkanrt$animation.columns(); }
}
