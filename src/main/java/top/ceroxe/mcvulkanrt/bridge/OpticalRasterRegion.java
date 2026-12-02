package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Iterator;
import java.util.NoSuchElementException;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.mixin.RenderSectionRegionAccess;

/** Raster-only view over the same immutable chunk copies used by optical compilation. */
public final class OpticalRasterRegion extends RenderSectionRegion {
    private final RenderSectionRegion original;
    private final OpticalBlockMaterials.Snapshot optics;
    private final boolean fallback;
    private LongArrayList omittedModels;

    public OpticalRasterRegion(RenderSectionRegion original, OpticalBlockMaterials.Snapshot optics) {
        this(original, optics, false);
    }

    private OpticalRasterRegion(RenderSectionRegion original, OpticalBlockMaterials.Snapshot optics, boolean fallback) {
        this(original, (RenderSectionRegionAccess) original, optics, fallback);
    }

    private OpticalRasterRegion(RenderSectionRegion original, RenderSectionRegionAccess access,
            OpticalBlockMaterials.Snapshot optics, boolean fallback) {
        super(access.mcvulkanrt$level(), access.mcvulkanrt$minSectionX(), access.mcvulkanrt$minSectionY(),
                access.mcvulkanrt$minSectionZ(), access.mcvulkanrt$sections());
        this.original = original;
        this.optics = optics;
        this.fallback = fallback;
    }

    public RenderSectionRegion original() { return original; }
    public boolean isFallback() { return fallback; }
    public boolean omittedModels() { return omittedModels != null; }

    public OpticalRasterRegion fallback() {
        var view = new OpticalRasterRegion(original, optics, true);
        view.omittedModels = omittedModels;
        return view;
    }

    /** Same iteration order and mutable cursor convention as BlockPos.betweenClosed. */
    public Iterable<BlockPos> fallbackPositions() {
        return () -> new Iterator<>() {
            private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            private int index;

            @Override public boolean hasNext() { return index < omittedModels.size(); }

            @Override public BlockPos next() {
                if (!hasNext()) throw new NoSuchElementException();
                return cursor.set(omittedModels.getLong(index++));
            }
        };
    }

    @Override public BlockState getBlockState(BlockPos pos) {
        var state = original.getBlockState(pos);
        return fallback ? state : optics.rasterState(state);
    }

    @Override public FluidState getFluidState(BlockPos pos) {
        // Waterlogging belongs to the unfiltered block state, including on the optical fallback pass.
        if (original instanceof TerrainSectionSnapshot snapshot) return snapshot.getFluidState(pos);
        return super.getFluidState(pos);
    }

    public BlockState compileState(BlockPos pos, BlockState state) {
        if (fallback) return state;
        var raster = optics.rasterState(state);
        if (state != raster) {
            if (omittedModels == null) omittedModels = new LongArrayList();
            omittedModels.add(pos.asLong());
        }
        return raster;
    }
}
