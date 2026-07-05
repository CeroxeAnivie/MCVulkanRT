package top.ceroxe.mcvulkanrt.renderer.scene;

@FunctionalInterface
public interface VoxelMaterialClassifier {
    VoxelMaterialClassifier DEFAULT_CONSERVATIVE = (blockStateId, fluidAmount) -> blockStateId != 0 || fluidAmount > 0;

    boolean isRenderable(int blockStateId, int fluidAmount);
}
