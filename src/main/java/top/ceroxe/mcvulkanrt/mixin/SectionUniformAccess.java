package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import top.ceroxe.mcvulkanrt.bridge.SectionUniformBatch;

@Mixin(DynamicUniforms.class)
interface SectionUniformAccess extends SectionUniformBatch.Access {
    @Override @Accessor("chunkSections")
    DynamicUniformStorage<ChunkSectionInfo> mcvulkanrt$chunkSections();
}
