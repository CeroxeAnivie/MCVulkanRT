package top.ceroxe.mcvulkanrt.minecraft.world;

/** Independent asynchronous work lanes; newer work supersedes only the same lane. */
public enum McCompileLane {
    SOURCE_GEOMETRY(McSectionDependency.SOURCE.bit()),
    MATERIAL(McSectionDependency.MATERIAL.bit()),
    LIGHTING(McSectionDependency.LIGHTING.bit()),
    FULL_SECTION(McSectionDependency.ALL);

    private final int dependencyMask;

    McCompileLane(int dependencyMask) {
        this.dependencyMask = dependencyMask;
    }

    public int dependencyMask() {
        return dependencyMask;
    }
}
