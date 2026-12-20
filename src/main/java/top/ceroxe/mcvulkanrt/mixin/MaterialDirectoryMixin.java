package top.ceroxe.mcvulkanrt.mixin;

import java.util.Map;
import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

/** Keep sidecars out of the colour atlas and its mip chains. Explicit sprite sources are untouched. */
@Mixin(DirectoryLister.class)
abstract class MaterialDirectoryMixin {
    @ModifyExpressionValue(method="run",at=@At(value="INVOKE",target="Lnet/minecraft/resources/FileToIdConverter;listMatchingResources(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"))
    private Map<Identifier,Resource> mcvulkanrt$colourEntries(Map<Identifier,Resource> files){
        Map<Identifier,Resource> colors=null;
        for(var id:files.keySet()){
            String path=id.getPath();
            if(!(path.endsWith("_n.png")||path.endsWith("_s.png")))continue;
            if(!files.containsKey(id.withPath(path.substring(0,path.length()-6)+".png")))continue;
            if(colors==null)colors=new java.util.LinkedHashMap<>(files);
            colors.remove(id);
        }
        return colors==null?files:colors;
    }
}
