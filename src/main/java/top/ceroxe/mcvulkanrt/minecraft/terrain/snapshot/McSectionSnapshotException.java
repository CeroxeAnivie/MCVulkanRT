package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/**
 * A causal extraction failure. No low-level extractor is allowed to replace one of these
 * failures with invented air, black tint, or zero light.
 */
public final class McSectionSnapshotException extends RuntimeException {
    private final McSectionSnapshotStage stage;
    private final SectionKey sectionKey;
    private final int blockX;
    private final int blockY;
    private final int blockZ;

    McSectionSnapshotException(
            McSectionSnapshotStage stage,
            SectionKey sectionKey,
            int blockX,
            int blockY,
            int blockZ,
            Throwable cause
    ) {
        super("Minecraft section snapshot failed at " + stage + " section=" + sectionKey
                + " block=(" + blockX + ", " + blockY + ", " + blockZ + ')', cause);
        this.stage = Objects.requireNonNull(stage, "stage");
        this.sectionKey = Objects.requireNonNull(sectionKey, "sectionKey");
        this.blockX = blockX;
        this.blockY = blockY;
        this.blockZ = blockZ;
    }

    public McSectionSnapshotStage stage() {
        return stage;
    }

    public SectionKey sectionKey() {
        return sectionKey;
    }

    public int blockX() {
        return blockX;
    }

    public int blockY() {
        return blockY;
    }

    public int blockZ() {
        return blockZ;
    }
}
