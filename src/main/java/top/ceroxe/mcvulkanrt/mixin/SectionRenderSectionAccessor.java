package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Main-thread publication access to the section's authoritative compiled metadata slot. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
public interface SectionRenderSectionAccessor {
    @Invoker("setSectionMesh")
    SectionMesh mcvulkanrt$setSectionMesh(SectionMesh sectionMesh);
}
