package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.tags.FluidTags;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Section-local water union, compiled from vanilla's fluid cells and four unoffset corner heights. */
public final class WaterMediumGeometry {
    public static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("mcvulkanrt.experimentalWater"));
    static final String PROFILE = "water";
    private static final Medium WATER = new Medium(new Rgb(.085f, .035f, .017f), 1.333f);
    // Vanilla's summation order can differ across neighboring cells. Match subpixel corners before welding.
    private static final int HEIGHT_SCALE = 4096;
    private static final long VISIBLE_TOP = Long.MIN_VALUE;
    private static final ThreadLocal<CompileState> SCRATCH = ThreadLocal.withInitial(CompileState::new);
    private final long[] heights = new long[16 * 16 * 16];
    private final byte[] continuations = new byte[16 * 16 * 16];
    private final BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
    static final int DOWN=1, UP=2, NORTH=4, SOUTH=8, WEST=16, EAST=32;
    private final IntArrayList cells = new IntArrayList();

    private static final class CompileState {
        WaterMediumGeometry geometry;
        boolean active;
    }

    WaterMediumGeometry() {}

    public static void beginSection() {
        var state = SCRATCH.get();
        if (state.active && state.geometry != null) state.geometry.clear();
        state.active = true;
    }

    public static void waterCell(int x, int y, int z, float fluidHeight) {
        var state = SCRATCH.get();
        if (!state.active) return;
        if (state.geometry == null) state.geometry = new WaterMediumGeometry();
        state.geometry.occupy(x, y, z, fluidHeight);
    }

    public static void cornerHeights(int x, int y, int z, float nw, float sw, float se, float ne) {
        var state = SCRATCH.get();
        if (state.active) state.geometry.slopedTop(x, y, z, nw, sw, se, ne);
    }

    /** Reads the section compiler's one-cell halo only at a partition face. */
    public static void captureContinuations(BlockAndTintGetter level, BlockPos pos) {
        int x=pos.getX()&15, y=pos.getY()&15, z=pos.getZ()&15;
        if(x!=0 && x!=15 && y!=0 && y!=15 && z!=0 && z!=15)return;
        var state=SCRATCH.get();
        if(!state.active || state.geometry==null)return;
        var geometry=state.geometry;
        var p=geometry.neighbor;
        int mask=0;
        if(x==0 && level.getFluidState(p.setWithOffset(pos,-1,0,0)).is(FluidTags.WATER))mask|=WEST;
        if(x==15 && level.getFluidState(p.setWithOffset(pos,1,0,0)).is(FluidTags.WATER))mask|=EAST;
        if(y==0 && level.getFluidState(p.setWithOffset(pos,0,-1,0)).is(FluidTags.WATER))mask|=DOWN;
        if(y==15 && level.getFluidState(p.setWithOffset(pos,0,1,0)).is(FluidTags.WATER))mask|=UP;
        if(z==0 && level.getFluidState(p.setWithOffset(pos,0,0,-1)).is(FluidTags.WATER))mask|=NORTH;
        if(z==15 && level.getFluidState(p.setWithOffset(pos,0,0,1)).is(FluidTags.WATER))mask|=SOUTH;
        geometry.continuations[key(x,y,z)]=(byte)mask;
    }

    public static void rasterTop(int x, int y, int z) {
        var state = SCRATCH.get();
        if (state.active) state.geometry.markRasterTop(x, y, z);
    }

    public static OpticalMediumMesh finishSection() {
        var state = SCRATCH.get();
        state.active = false;
        var geometry = state.geometry;
        if (geometry == null || geometry.cells.isEmpty()) return null;
        try { return geometry.mesh(); }
        finally { geometry.clear(); }
    }

    void occupy(int x, int y, int z) {
        occupy(x, y, z, 1f);
    }

    void occupy(int x, int y, int z, float fluidHeight) {
        int key = key(x, y, z);
        if (heights[key] == 0) {
            cells.add(key);
        }
        int height = quantize(fluidHeight);
        continuations[key] = 0;
        heights[key] = pack(height, height, height, height);
    }

    void slopedTop(int x, int y, int z, float nw, float sw, float se, float ne) {
        heights[key(x, y, z)] = pack(quantize(nw), quantize(sw), quantize(se), quantize(ne));
    }

    void markRasterTop(int x, int y, int z) {
        heights[key(x, y, z)] |= VISIBLE_TOP;
    }

    private void clear() {
        if (cells.size() > heights.length / 4) Arrays.fill(heights, 0);
        else for (int i = 0; i < cells.size(); i++) heights[cells.getInt(i)] = 0;
        cells.clear();
    }

    OpticalMediumMesh mesh() {
        if (cells.isEmpty()) return null;
        // getOwnHeight() is the exposed top height, not the filled height of a cell
        // connected to water above. Such cells reach the next cell's bottom plane.
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            if (occupied(x, y + 1, z) || (continuations[key]&UP)!=0) heights[key] = (heights[key] & VISIBLE_TOP)
                    | pack(HEIGHT_SCALE, HEIGHT_SCALE, HEIGHT_SCALE, HEIGHT_SCALE);
        }
        var builder = new OpticalMediumMesh.Builder();
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            long packed = heights[key];
            if ((packed & VISIBLE_TOP) != 0 && !occupied(x, y + 1, z)) emitTop(builder, x, y, z, packed);
        }
        builder.endWaterSurfaceRange();
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            boolean up = occupied(x, y + 1, z), down = occupied(x, y - 1, z);
            boolean north = occupied(x, y, z - 1), south = occupied(x, y, z + 1);
            boolean west = occupied(x - 1, y, z), east = occupied(x + 1, y, z);
            if (up && down && north && south && west && east) continue;
            long packed = heights[key];
            float nw = y + height(packed, 0), sw = y + height(packed, 1);
            float se = y + height(packed, 2), ne = y + height(packed, 3);
            int x1 = x + 1, z1 = z + 1;
            builder.cell(x * 3 + 1, y, z * 3 + 1);
            int mask=continuations[key];
            if ((mask&UP)!=0 && (packed&VISIBLE_TOP)==0) builder.markNextFaceAsContinuation();
            if (!up && (packed & VISIBLE_TOP) == 0) emitTop(builder, x, y, z, packed);
            if ((mask&DOWN)!=0) builder.markNextFaceAsContinuation();
            if (!down) builder.face(x,y,z, x1,y,z, x1,y,z1, x,y,z1);
            if ((mask&NORTH)!=0) builder.markNextFaceAsContinuation();
            if (!north) builder.face(x,y,z, x,nw,z, x1,ne,z, x1,y,z);
            if ((mask&SOUTH)!=0) builder.markNextFaceAsContinuation();
            if (!south) builder.face(x,y,z1, x1,y,z1, x1,se,z1, x,sw,z1);
            if ((mask&WEST)!=0) builder.markNextFaceAsContinuation();
            if (!west) builder.face(x,y,z, x,y,z1, x,sw,z1, x,nw,z);
            if ((mask&EAST)!=0) builder.markNextFaceAsContinuation();
            if (!east) builder.face(x1,y,z, x1,ne,z, x1,se,z1, x1,y,z1);
        }
        return builder.build(PROFILE, WATER);
    }

    private static void emitTop(OpticalMediumMesh.Builder builder, int x, int y, int z, long packed) {
        builder.cell(x * 3 + 1, y, z * 3 + 1);
        builder.face(x, y + height(packed, 0), z, x, y + height(packed, 1), z + 1,
                x + 1, y + height(packed, 2), z + 1, x + 1, y + height(packed, 3), z);
    }

    private boolean occupied(int x, int y, int z) {
        // A section is a closed ownership unit. Equal-medium caps are paired by the provider;
        // the actual water surface is not split or offset at section boundaries.
        return (x | y | z) >= 0 && x < 16 && y < 16 && z < 16 && heights[key(x, y, z)] != 0;
    }

    private static int key(int x, int y, int z) { return x | z << 4 | y << 8; }
    private static int quantize(float value) { return Math.clamp(Math.round(value * HEIGHT_SCALE), 1, HEIGHT_SCALE); }
    private static float height(long packed, int corner) { return (packed >>> (corner * 16) & 0x1fff) / (float) HEIGHT_SCALE; }
    private static long pack(int nw, int sw, int se, int ne) {
        return nw | (long) sw << 16 | (long) se << 32 | (long) ne << 48;
    }
}
