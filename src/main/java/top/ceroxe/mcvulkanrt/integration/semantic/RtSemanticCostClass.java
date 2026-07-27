package top.ceroxe.mcvulkanrt.integration.semantic;

/** Expected work shape, kept separate from correctness support. */
public enum RtSemanticCostClass {
    FRAME_CONSTANTS(false),
    INSTANCE_APPEARANCE(false),
    INSTANCE_TRANSFORM(false),
    SCENE_LIGHT_UPDATE(false),
    MATERIAL_GENERATION(false),
    TEXTURE_GENERATION(true),
    SECTION_MESH_GENERATION(true),
    CPU_DEFORMED_MESH_GENERATION(true),
    TRANSIENT_MESH_INSTANCE_CHURN(true);

    private final boolean highCost;

    RtSemanticCostClass(boolean highCost) {
        this.highCost = highCost;
    }

    public boolean highCost() {
        return highCost;
    }
}
