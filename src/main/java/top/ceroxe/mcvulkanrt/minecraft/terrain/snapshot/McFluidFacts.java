package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.FluidState;

import java.util.Objects;

/** Geometry identity and model height input for one Vanilla fluid state. */
public record McFluidFacts(int blockStateId, int familyId, byte amount) {
    private static final McFluidFacts EMPTY = new McFluidFacts(0, 0, (byte) 0);

    static McFluidFacts empty() {
        return EMPTY;
    }

    static McFluidFacts capture(FluidState state, McFluidFamilyIds familyIds) {
        Objects.requireNonNull(state, "state");
        if (state.isEmpty()) {
            return EMPTY;
        }
        int amount = state.getAmount();
        if (amount <= 0 || amount > 255) {
            throw new IllegalStateException("non-empty Vanilla fluid amount outside [1,255]: " + amount);
        }
        return new McFluidFacts(
                Block.getId(state.createLegacyBlock()),
                familyIds.idOf(state.getType()),
                (byte) amount
        );
    }

    boolean present() {
        return Byte.toUnsignedInt(amount) > 0;
    }
}
