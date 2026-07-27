package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Primitive-only common block-entity values copied from the live owner. */
public record RtBlockEntitySnapshotData(int typeId, int blockStateId, int packedLight) {
}
