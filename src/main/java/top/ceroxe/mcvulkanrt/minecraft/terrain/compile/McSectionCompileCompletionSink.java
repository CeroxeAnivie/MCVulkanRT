package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletion;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompletionOffer;

/** Thread-safe success transport, normally bound to McCompileCompletionCoordinator::offer. */
@FunctionalInterface
public interface McSectionCompileCompletionSink {
    McCompletionOffer offer(McCompileCompletion<McSectionSnapshotCompilation> completion);
}
