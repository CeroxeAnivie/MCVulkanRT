package top.ceroxe.mcvulkanrt.renderer.scene;

@FunctionalInterface
public interface VoxelMaterialClassifier {
    VoxelMaterialClassifier DEFAULT_CONSERVATIVE = (blockStateId, fluidAmount, materialFlags) ->
            (materialFlags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0 || fluidAmount > 0;

    boolean isRenderable(int blockStateId, int fluidAmount, int materialFlags);
}
