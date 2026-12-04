package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(RenderSection.class)
interface SectionBuildAccess {
    @Invoker("createCompileTask") SectionTask mcvulkanrt$createCompileTask(RenderSectionRegion region);
    @Invoker("setSectionMesh") SectionMesh mcvulkanrt$setSectionMesh(SectionMesh mesh);
    @Invoker("releaseSectionMesh") void mcvulkanrt$releaseSectionMesh(SectionMesh mesh);
}
