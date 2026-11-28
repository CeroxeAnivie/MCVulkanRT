package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSectionRegion.class)
public interface RenderSectionRegionAccess {
    @Accessor("level") ClientLevel mcvulkanrt$level();
    @Accessor("minSectionX") int mcvulkanrt$minSectionX();
    @Accessor("minSectionY") int mcvulkanrt$minSectionY();
    @Accessor("minSectionZ") int mcvulkanrt$minSectionZ();
    @Accessor("sections") SectionCopy[] mcvulkanrt$sections();
}
