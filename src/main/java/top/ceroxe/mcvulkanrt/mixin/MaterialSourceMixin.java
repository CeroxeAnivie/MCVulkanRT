package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.sources.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import top.ceroxe.mcvulkanrt.bridge.MaterialSource;

@Mixin({SingleFile.class,DirectoryLister.class,PalettedPermutations.class,Unstitcher.class})
abstract class MaterialSourceMixin {
    @ModifyVariable(method="run",at=@At("HEAD"),argsOnly=true,ordinal=0)
    private SpriteSource.Output mcvulkanrt$materialSource(SpriteSource.Output output){
        return MaterialSource.wrap((SpriteSource)(Object)this,output);
    }
}
