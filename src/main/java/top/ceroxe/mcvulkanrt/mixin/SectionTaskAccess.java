package top.ceroxe.mcvulkanrt.mixin;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionTask.class)
interface SectionTaskAccess {
    @Accessor("isCancelled") AtomicBoolean mcvulkanrt$cancelled();
    @Accessor("isCompleted") AtomicBoolean mcvulkanrt$completed();
}
