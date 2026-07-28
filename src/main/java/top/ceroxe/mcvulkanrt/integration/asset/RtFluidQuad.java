package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;

/** Reused mutable handoff from the allocation-free fluid walker to the exact-sized emitter. */
final class RtFluidQuad {
    final float[] positions = new float[12];
    final float[] uvs = new float[8];
    Direction direction;
    long materialId;
    int tintRgb;
    int packedLight;
}
