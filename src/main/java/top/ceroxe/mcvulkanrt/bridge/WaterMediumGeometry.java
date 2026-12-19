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
    public static final boolean ENABLED = !top.ceroxe.mcvulkanrt.RenderSettings.VANILLA_WATER.startedEnabled();
    static final String PROFILE = "water";
    private static final Medium WATER = new Medium(new Rgb(.085f, .035f, .017f), 1.333f);
    // Vanilla's summation order can differ across neighboring cells. Match subpixel corners before welding.
    private static final int HEIGHT_SCALE = 4096;
    private static final ThreadLocal<CompileState> SCRATCH = ThreadLocal.withInitial(CompileState::new);
    private final long[] heights = new long[16 * 16 * 16];
    private final byte[] continuations = new byte[16 * 16 * 16];
    private final byte[] visibleFaces = new byte[16 * 16 * 16];
    private final IntArrayList nonTopCells = new IntArrayList();
    private final OpticalMediumMesh.Builder meshScratch = new OpticalMediumMesh.Builder();
    private int currentCell;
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

    /** The host calls addFace only after deciding visibility (also for waterlogged blocks).
     * Its first edge runs across the top of each vertical quad in outward winding order. */
    public static void rasterFace(float x0,float z0,float x1,float z1,float x2,float z2) {
        var state = SCRATCH.get();
        if (!state.active) return;
        int face;
        if (x0==x1 && x1==x2) face=z1>z0?EAST:WEST;
        else if (z0==z1 && z1==z2) face=x1>x0?NORTH:SOUTH;
        else face=(z1-z0)*(x2-x0)>(x1-x0)*(z2-z0)?UP:DOWN;
        state.geometry.markFace(state.geometry.currentCell,face);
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
        currentCell=key;
        if (heights[key] == 0) {
            cells.add(key);
        }
        int height = quantize(fluidHeight);
        continuations[key] = 0;
        visibleFaces[key] = 0;
        heights[key] = pack(height, height, height, height);
    }

    void slopedTop(int x, int y, int z, float nw, float sw, float se, float ne) {
        heights[key(x, y, z)] = pack(quantize(nw), quantize(sw), quantize(se), quantize(ne));
    }

    private void markFace(int key,int face) {
        if (face!=UP && (visibleFaces[key]&~UP)==0) nonTopCells.add(key);
        visibleFaces[key]|=(byte)face;
    }

    private void clear() {
        if (cells.size() > heights.length / 4) Arrays.fill(heights, 0);
        else for (int i = 0; i < cells.size(); i++) heights[cells.getInt(i)] = 0;
        cells.clear();
        nonTopCells.clear();
    }

    OpticalMediumMesh mesh() {
        if (cells.isEmpty()) return null;
        try { return buildMesh(meshScratch); }
        finally { meshScratch.reset(); }
    }

    private OpticalMediumMesh buildMesh(OpticalMediumMesh.Builder builder) {
        // getOwnHeight() is the exposed top height, not the filled height of a cell
        // connected to water above. Such cells reach the next cell's bottom plane.
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            if (occupied(x, y + 1, z) || (continuations[key]&UP)!=0) heights[key] = pack(HEIGHT_SCALE, HEIGHT_SCALE, HEIGHT_SCALE, HEIGHT_SCALE);
        }
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            long packed = heights[key];
            if ((visibleFaces[key]&UP)!=0) emitTop(builder, x, y, z, packed);
        }
        for(int i=0;i<nonTopCells.size();i++){
            int key=nonTopCells.getInt(i), visible=visibleFaces[key];
            for(int face=DOWN;face<=EAST;face<<=1) if(face!=UP && (visible&face)!=0){
                builder.waterRasterInset(face | (visible&(UP|DOWN)));
                emitFace(builder,key,face,heights[key]);
            }
        }
        builder.endWaterSurfaceRange();
        for (int i = 0; i < cells.size(); i++) {
            int key = cells.getInt(i), x = key & 15, z = key >> 4 & 15, y = key >> 8;
            boolean up = occupied(x, y + 1, z), down = occupied(x, y - 1, z);
            boolean north = occupied(x, y, z - 1), south = occupied(x, y, z + 1);
            boolean west = occupied(x - 1, y, z), east = occupied(x + 1, y, z);
            if (up && down && north && south && west && east) continue;
            long packed = heights[key];
            int hidden=~(visibleFaces[key]|(up?UP:0)|(down?DOWN:0)|(north?NORTH:0)|(south?SOUTH:0)|(west?WEST:0)|(east?EAST:0));
            if((hidden&UP)!=0){
                if((continuations[key]&UP)!=0) builder.markNextFaceAsContinuation();
                emitTop(builder,x,y,z,packed);
            }
            for(int face=DOWN;face<=EAST;face<<=1) if(face!=UP && (hidden&face)!=0){
                if((continuations[key]&face)!=0) builder.markNextFaceAsContinuation();
                emitFace(builder,key,face,packed);
            }
        }
        return builder.build(PROFILE, WATER);
    }

    private static void emitFace(OpticalMediumMesh.Builder builder,int key,int face,long packed){
        int x=key&15,z=key>>4&15,y=key>>8,x1=x+1,z1=z+1;
        if(face==UP){emitTop(builder,x,y,z,packed);return;}
        builder.cell(x*3+1,y,z*3+1);
        switch(face){
            case DOWN -> builder.face(x,y,z, x1,y,z, x1,y,z1, x,y,z1);
            case NORTH -> builder.face(x,y,z, x,y+height(packed,0),z, x1,y+height(packed,3),z, x1,y,z);
            case SOUTH -> builder.face(x,y,z1, x1,y,z1, x1,y+height(packed,2),z1, x,y+height(packed,1),z1);
            case WEST -> builder.face(x,y,z, x,y,z1, x,y+height(packed,1),z1, x,y+height(packed,0),z);
            case EAST -> builder.face(x1,y,z, x1,y+height(packed,3),z, x1,y+height(packed,2),z1, x1,y,z1);
            default -> throw new AssertionError(face);
        }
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
