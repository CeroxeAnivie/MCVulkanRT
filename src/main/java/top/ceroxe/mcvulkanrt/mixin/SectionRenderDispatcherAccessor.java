package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Narrow access to the compiler generation selected by Minecraft resource reloads. */
@Mixin(SectionRenderDispatcher.class)
public interface SectionRenderDispatcherAccessor {
    @Accessor("sectionCompiler")
    SectionCompiler mcvulkanrt$getSectionCompiler();
}
