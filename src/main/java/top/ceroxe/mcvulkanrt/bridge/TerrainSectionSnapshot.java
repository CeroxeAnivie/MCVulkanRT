package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.mixin.RenderSectionRegionAccess;

/** A worker-local read view of the immutable section copies for one compile. */
public final class TerrainSectionSnapshot extends RenderSectionRegion implements AutoCloseable {
    private static final int BORDER = 2;
    private static final int SIDE = SectionPos.SECTION_SIZE + 2 * BORDER;
    private static final ThreadLocal<Storage> WORKER_STORAGE = ThreadLocal.withInitial(Storage::new);

    private final RenderSectionRegion source;
    private final int minX, minY, minZ;
    private Storage storage;

    public TerrainSectionSnapshot(RenderSectionRegion source, SectionPos section) {
        this(source, (RenderSectionRegionAccess) source, section);
    }

    private TerrainSectionSnapshot(RenderSectionRegion source, RenderSectionRegionAccess access, SectionPos section) {
        super(access.mcvulkanrt$level(), access.mcvulkanrt$minSectionX(), access.mcvulkanrt$minSectionY(),
                access.mcvulkanrt$minSectionZ(), access.mcvulkanrt$sections());
        this.source = source;
        minX = section.minBlockX() - BORDER;
        minY = section.minBlockY() - BORDER;
        minZ = section.minBlockZ() - BORDER;
        var reusable = WORKER_STORAGE.get();
        storage = reusable.inUse ? new Storage() : reusable;
        storage.inUse = true;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        var active = storage;
        if (active == null) return source.getBlockState(pos);
        int x = pos.getX() - minX;
        int y = pos.getY() - minY;
        int z = pos.getZ() - minZ;
        if ((x | y | z) < 0 || x >= SIDE || y >= SIDE || z >= SIDE) return source.getBlockState(pos);
        int index = x + SIDE * (z + SIDE * y);
        BlockState state = active.states[index];
        if (state == null) {
            state = source.getBlockState(pos);
            active.states[index] = state;
        }
        return state;
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public void close() {
        if (storage == null) return;
        Arrays.fill(storage.states, null);
        storage.inUse = false;
        storage = null;
    }

    private static final class Storage {
        final BlockState[] states = new BlockState[SIDE * SIDE * SIDE];
        boolean inUse;
    }
}
