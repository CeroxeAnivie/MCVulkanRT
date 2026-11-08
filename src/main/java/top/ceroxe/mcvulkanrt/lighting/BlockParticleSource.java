package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Provenance from MC's synchronous block animation, never a proximity guess. */
public record BlockParticleSource(ClientLevel level, long position) {
    private static final ThreadLocal<BlockParticleSource> CURRENT = new ThreadLocal<>();
    private static long attributed, suppressed;

    public static BlockParticleSource current() { return CURRENT.get(); }
    public static long attributed() { return attributed; }
    public static long suppressed() { return suppressed; }
    public static void attributedParticle() { attributed++; }
    public static void suppressedParticle() { suppressed++; }

    public boolean represented(BlockLightIndex.SectionRange range) {
        return net.minecraft.client.Minecraft.getInstance().level == level
                && (range == null || range.contains(new BlockLightIndex.Section(
                        BlockPos.getX(position) >> 4, BlockPos.getY(position) >> 4, BlockPos.getZ(position) >> 4)))
                && ClientBlockLights.index().level(BlockPos.getX(position), BlockPos.getY(position), BlockPos.getZ(position)) > 0;
    }

    public static Scope open(ClientLevel level, BlockState state, BlockPos pos) {
        var previous = CURRENT.get();
        boolean emitting = state.getLightEmission() > 0 || ClientBlockLights.index().level(pos.getX(), pos.getY(), pos.getZ()) > 0;
        if (emitting) CURRENT.set(new BlockParticleSource(level, pos.asLong()));
        else CURRENT.remove();
        return new Scope(previous);
    }

    /** Restores nested animation calls and clears roots even when a particle provider throws. */
    public record Scope(BlockParticleSource previous) implements AutoCloseable {
        @Override public void close() {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
