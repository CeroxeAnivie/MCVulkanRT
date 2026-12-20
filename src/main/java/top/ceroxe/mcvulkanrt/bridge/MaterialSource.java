package top.ceroxe.mcvulkanrt.bridge;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.sources.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

/** Preserve the source of an aliased or generated sprite across atlas stitching. The
 * loader, not the global sprite name, owns this association (including on reload). */
public record MaterialSource(Identifier file,Unstitcher.Region region,double divisorX,double divisorY) {
    public MaterialSource(Identifier file){this(file,null,1,1);}
    public interface Access {
        void mcvulkanrt$source(MaterialSource source);
        MaterialSource mcvulkanrt$source();
    }
    static MaterialSource of(Object sprite){return sprite instanceof Access a?a.mcvulkanrt$source():null;}
    // A pack may override a minecraft: texture without renaming it. Only the
    // game's own resources may use the built-in material family presets.
    public static boolean vanilla(ResourceManager resources,Identifier base,Object sprite){
        var source=of(sprite);
        return base!=null&&base.getNamespace().equals("minecraft")&&resources.getResource(source==null?base:source.file)
                .flatMap(net.minecraft.server.packs.resources.Resource::knownPackInfo)
                .filter(net.minecraft.server.packs.repository.KnownPack::isVanilla).isPresent();
    }
    static Identifier side(ResourceManager resources,Identifier base,MaterialSource source,String suffix){
        Identifier direct=LabPbr.sibling(base,suffix);
        return source==null||resources.getResource(direct).isPresent()?direct:LabPbr.sibling(source.file,suffix);
    }
    public static boolean mapped(ResourceManager resources,Identifier base,Object sprite){
        var source=of(sprite);
        return resources.getResource(side(resources,base,source,"_n")).isPresent()
                ||resources.getResource(side(resources,base,source,"_s")).isPresent();
    }
    public static SpriteSource.Output wrap(SpriteSource input,SpriteSource.Output output){
        Map<Identifier,MaterialSource> names=new HashMap<>();
        if(input instanceof SingleFile single){
            if(single.spriteId().isEmpty()||single.resourceId().equals(single.spriteId().get()))return output;
            names.put(single.spriteId().get(),new MaterialSource(SpriteSource.TEXTURE_ID_CONVERTER.idToFile(single.resourceId())));
        }else if(input instanceof DirectoryLister dir){
            if(dir.idPrefix().equals(dir.sourcePath()+"/"))return output;
        }else if(input instanceof PalettedPermutations palette){
            for(var id:palette.textures())for(var key:palette.permutations().keySet())
                names.put(id.withSuffix(palette.separator()+key),new MaterialSource(SpriteSource.TEXTURE_ID_CONVERTER.idToFile(id)));
        }else if(input instanceof Unstitcher parts){
            var file=SpriteSource.TEXTURE_ID_CONVERTER.idToFile(parts.resource());
            for(var region:parts.regions())names.put(region.sprite(),new MaterialSource(file,region,parts.xDivisor(),parts.yDivisor()));
        }
        return new SpriteSource.Output(){
            public void removeAll(Predicate<Identifier> filter){output.removeAll(filter);}
            public void add(Identifier id,SpriteSource.DiscardableLoader original){
                MaterialSource source=input instanceof DirectoryLister dir
                    ?new MaterialSource(id.withPath("textures/"+dir.sourcePath()+"/"+id.getPath().substring(dir.idPrefix().length())+".png"))
                    :names.get(id);
                if(source==null){output.add(id,original);return;}
                output.add(id,new SpriteSource.DiscardableLoader(){
                    public void discard(){original.discard();}
                    public SpriteContents get(SpriteResourceLoader loader){
                        var sprite=original.get(loader);
                        if(sprite!=null&&sprite.name().equals(id))((Access)(Object)sprite).mcvulkanrt$source(source);
                        return sprite;
                    }
                });
            }
        };
    }
}
