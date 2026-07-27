package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Validation shared by the Minecraft capture adapter and immutable snapshots. */
final class RtPackedLight {
    private RtPackedLight() {
    }

    static int requireVanilla(int packedLight) {
        int block = packedLight >>> 4 & 0x0f;
        int sky = packedLight >>> 20 & 0x0f;
        if (packedLight != (block << 4 | sky << 20)) {
            throw new IllegalArgumentException("packed light contains bits outside vanilla block/sky coordinates");
        }
        return packedLight;
    }
}
