package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateDeadline;

@Mixin(SectionTask.class)
abstract class SectionTaskDeadlineMixin implements ChunkUpdateDeadline.Task {
    @Unique private @Nullable ChunkUpdateDeadline mcvulkanrt$deadline;

    @Override public @Nullable ChunkUpdateDeadline mcvulkanrt$deadline() { return mcvulkanrt$deadline; }

    @Override public void mcvulkanrt$deadline(ChunkUpdateDeadline deadline) { mcvulkanrt$deadline = deadline; }
}
