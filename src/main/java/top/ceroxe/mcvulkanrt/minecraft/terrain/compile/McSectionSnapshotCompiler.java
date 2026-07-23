package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;

/** Narrow worker port; production binds it to McSectionSnapshotAssembler::compile. */
@FunctionalInterface
public interface McSectionSnapshotCompiler {
    McSectionSnapshotCompilation compile(McSectionSnapshotSource source);
}
