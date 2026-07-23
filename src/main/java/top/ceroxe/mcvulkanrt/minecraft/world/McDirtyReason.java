package top.ceroxe.mcvulkanrt.minecraft.world;

/** Stable causality bits retained when repeated invalidations coalesce. */
public enum McDirtyReason {
    CHUNK_ENTER(1),
    CHUNK_PACKET_REPLACEMENT(1 << 1),
    BLOCK_MUTATION(1 << 2),
    NEIGHBOR_CHANGE(1 << 3),
    LIGHT_CHANGE(1 << 4),
    RESOURCE_RELOAD(1 << 5),
    VANILLA_RENDER_DIRTY(1 << 6),
    ORACLE_CORRECTION(1 << 7),
    CHUNK_RETIRE(1 << 8),
    SECTION_BECAME_EMPTY(1 << 9),
    PLAYER_MUTATION(1 << 10);

    private static final int ALL_MASK = CHUNK_ENTER.bit
            | CHUNK_PACKET_REPLACEMENT.bit
            | BLOCK_MUTATION.bit
            | NEIGHBOR_CHANGE.bit
            | LIGHT_CHANGE.bit
            | RESOURCE_RELOAD.bit
            | VANILLA_RENDER_DIRTY.bit
            | ORACLE_CORRECTION.bit
            | CHUNK_RETIRE.bit
            | SECTION_BECAME_EMPTY.bit
            | PLAYER_MUTATION.bit;

    private final int bit;

    McDirtyReason(int bit) {
        this.bit = bit;
    }

    public int bit() {
        return bit;
    }

    public static int requireValidMask(int mask) {
        if (mask <= 0 || (mask & ~ALL_MASK) != 0) {
            throw new IllegalArgumentException("invalid dirty-reason mask: " + mask);
        }
        return mask;
    }
}
