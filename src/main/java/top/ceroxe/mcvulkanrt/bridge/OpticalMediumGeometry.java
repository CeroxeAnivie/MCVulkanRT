package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.Shapes;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials.Profile;

/** Compiles dielectric exteriors from block occupancy rather than culled raster quads. */
public final class OpticalMediumGeometry {
    private static final int SIZE = 16;
    private static final int SECTION_VOLUME = SIZE * SIZE * SIZE;
    private static final int HALO_SIZE = SIZE + 2;
    private static final int HALO_PLANE = HALO_SIZE * HALO_SIZE;
    static final int FULL = 0b111_111_111;
    // Vanilla pane post and arms are 2 model pixels wide. The same grid on every solid
    // face keeps pane-to-cube seams and the triangulation on opposing sections conforming.
    private static final float[] GRID = {0, 7 / 16f, 9 / 16f, 1};

    private OpticalMediumGeometry() {}

    /** One compiler invocation owns a sparse list of candidates read by the vanilla loop. */
    public static final class Capture {
        private IntArrayList candidates;
        private long[] captured;
        private final int originX, originY, originZ;
        private final OpticalBlockMaterials.Snapshot optics;

        public Capture(SectionPos section) {
            this(section, OpticalBlockMaterials.snapshot());
        }

        public Capture(SectionPos section, OpticalBlockMaterials.Snapshot optics) {
            originX = section.minBlockX(); originY = section.minBlockY(); originZ = section.minBlockZ();
            this.optics = optics;
        }

        public boolean captures(BlockState state) {
            return !state.isAir() && (optics.forBlock(state) != null || isWater(state.getFluidState()));
        }

        public void add(BlockPos pos) {
            int x = pos.getX() - originX, y = pos.getY() - originY, z = pos.getZ() - originZ;
            if ((x | y | z) < 0 || x >= SIZE || y >= SIZE || z >= SIZE) return;
            if (candidates == null) {
                candidates = new IntArrayList();
                captured = new long[SECTION_VOLUME / Long.SIZE];
            }
            int key = x | z << 4 | y << 8, word = key >>> 6;
            long bit = 1L << (key & 63);
            if ((captured[word] & bit) == 0) {
                captured[word] |= bit;
                candidates.add(key);
            }
        }

        public List<OpticalMediumMesh> finish(RenderSectionRegion region, SectionPos section) {
            if (candidates == null) return List.of();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            return finish((x, y, z) -> region.getBlockState(pos.set(section.minBlockX() + x,
                    section.minBlockY() + y, section.minBlockZ() + z)));
        }

        List<OpticalMediumMesh> finish(SectionBlocks section) {
            if (candidates == null) return List.of();
            Samples samples = null;
            Profile[] solids = null;
            short[] paneMasks = null, waterMasks = null;
            boolean splitWater = false;
            Set<Profile> splitProfiles = null;
            for (int i = 0; i < candidates.size(); i++) {
                int key = candidates.getInt(i), x = key & 15, y = key >>> 8, z = (key >>> 4) & 15;
                BlockState state = section.state(x, y, z);
                Profile profile = optics.forBlock(state);
                int solidMask = 0;
                if (profile != null) {
                    if (solids == null) solids = new Profile[SECTION_VOLUME];
                    solids[key] = profile;
                    solidMask = solidMask(state);
                    if (solidMask != FULL) {
                        if (paneMasks == null) paneMasks = new short[SECTION_VOLUME];
                        paneMasks[key] = (short) solidMask;
                        if (splitProfiles == null) splitProfiles = new HashSet<>();
                        splitProfiles.add(profile);
                    }
                }
                if (isWater(state.getFluidState())) {
                    int wetMask = FULL & ~solidMask;
                    if (wetMask == 0) continue;
                    if (waterMasks == null) {
                        waterMasks = new short[SECTION_VOLUME];
                        samples = new Samples(section);
                    }
                    waterMasks[key] = (short) wetMask;
                    splitWater |= wetMask != FULL;
                }
            }
            Map<Profile, OpticalMediumMesh.Builder> meshes = new LinkedHashMap<>();
            for (int i = 0; i < candidates.size(); i++) {
                int key = candidates.getInt(i), x = key & 15, y = key >>> 8, z = (key >>> 4) & 15;
                Profile profile = solids == null ? null : solids[key];
                if (profile != null) {
                    boolean split = splitProfiles != null && splitProfiles.contains(profile);
                    emit(x, y, z, solidMaskAt(key, paneMasks), split, paneMasks, solids, profile, null,
                            meshes.computeIfAbsent(profile, ignored -> new OpticalMediumMesh.Builder()));
                }
                if (waterMasks != null && waterMasks[key] != 0) {
                    var water = optics.water();
                    emit(x, y, z, waterMasks[key], splitWater, waterMasks, null, water, samples,
                            meshes.computeIfAbsent(water, ignored -> new OpticalMediumMesh.Builder(true)));
                }
            }
            List<OpticalMediumMesh> result = new ArrayList<>(meshes.size());
            meshes.forEach((profile, builder) -> {
                if (!builder.isEmpty()) result.add(builder.build(profile.id(), profile.medium()));
            });
            return List.copyOf(result);
        }
    }

    @FunctionalInterface
    interface SectionBlocks {
        BlockState state(int x, int y, int z);
    }

    private static final class Samples {
        // One halo provides connectivity, a second layer above is only needed for water corner heights.
        private final BlockState[] states = new BlockState[HALO_PLANE * (HALO_SIZE + 1)];
        private final SectionBlocks section;

        Samples(SectionBlocks section) { this.section = section; }

        BlockState state(int x, int y, int z) {
            int index = x + 1 + (z + 1) * HALO_SIZE + (y + 1) * HALO_PLANE;
            BlockState value = states[index];
            if (value == null) states[index] = value = section.state(x, y, z);
            return value;
        }

        boolean water(int x, int y, int z) { return isWater(state(x, y, z).getFluidState()); }

        boolean exposed(int x, int y, int z, Direction face, float height) {
            BlockState neighbor = state(x + face.getStepX(), y + face.getStepY(), z + face.getStepZ());
            // A closed water volume includes section caps and contacts with opaque blocks.
            // Cull fully covered faces, not exposed strips beside partial blocks or below a ceiling.
            if (isWater(neighbor.getFluidState())) return false;
            if (face == Direction.UP && height < 1.0f) return true;
            var occluder = neighbor.getFaceOcclusionShape(face.getOpposite());
            if (occluder == Shapes.block()) return false;
            if (occluder.isEmpty()) return true;
            var waterBounds = height == 1.0f ? Shapes.block() : Shapes.box(0, 0, 0, 1, height, 1);
            return !Shapes.blockOccludes(waterBounds, occluder, face);
        }

        @SuppressWarnings("deprecation") // Match the solid/non-solid corner rule in the vanilla fluid renderer.
        float waterHeight(int x, int y, int z) {
            BlockState state = state(x, y, z);
            FluidState fluid = state.getFluidState();
            if (!isWater(fluid)) return state.isSolid() ? -1 : 0;
            return water(x, y + 1, z) ? 1 : fluid.getOwnHeight();
        }
    }

    private static boolean isWater(FluidState fluid) { return Fluids.WATER.isSame(fluid.getType()); }

    private static int solidMask(BlockState state) {
        return OpticalBlockMaterials.isPane(state) ? OpticalBlockMaterials.paneMask(state) : FULL;
    }

    static int paneMask(boolean north, boolean south, boolean west, boolean east) {
        return (1 << 4) | (north ? 1 << 1 : 0) | (south ? 1 << 7 : 0) | (west ? 1 << 3 : 0) | (east ? 1 << 5 : 0);
    }

    private static void emit(int x, int y, int z, int mask, boolean split, short[] masks, Profile[] profiles,
            Profile profile, Samples water, OpticalMediumMesh.Builder builder) {
        int north = maskAt(x, y, z - 1, masks, profiles, profile) >>> 6;
        int south = maskAt(x, y, z + 1, masks, profiles, profile) << 6;
        int west = maskAt(x - 1, y, z, masks, profiles, profile) >>> 2;
        int east = maskAt(x + 1, y, z, masks, profiles, profile) << 2;
        int down = maskAt(x, y - 1, z, masks, profiles, profile);
        int up = maskAt(x, y + 1, z, masks, profiles, profile);
        if (mask == FULL && up == FULL && down == FULL && (north & 7) == 7 && (south & 0x1c0) == 0x1c0
                && (west & 0x49) == 0x49 && (east & 0x124) == 0x124) return;
        float y1 = y + 1;
        float nw = y1, sw = y1, se = y1, ne = y1;
        if (water != null && up != FULL) {
            nw = y + waterCorner(water, x, y, z, 3);
            sw = y + waterCorner(water, x, y, z + 1, 1);
            se = y + waterCorner(water, x + 1, y, z + 1, 0);
            ne = y + waterCorner(water, x + 1, y, z, 2);
        }
        if (!split) {
            builder.cell(x * 3 + 1, y, z * 3 + 1);
            if (north == 0) north(builder, x, x + 1, y, nw, ne, z,
                    water == null || water.exposed(x, y, z, Direction.NORTH, Math.max(nw, ne) - y));
            if (south == 0) south(builder, x, x + 1, y, sw, se, z + 1,
                    water == null || water.exposed(x, y, z, Direction.SOUTH, Math.max(sw, se) - y));
            if (west == 0) west(builder, x, y, nw, sw, z, z + 1,
                    water == null || water.exposed(x, y, z, Direction.WEST, Math.max(nw, sw) - y));
            if (east == 0) east(builder, x + 1, y, ne, se, z, z + 1,
                    water == null || water.exposed(x, y, z, Direction.EAST, Math.max(ne, se) - y));
            if (down == 0) bottom(builder, x, x + 1, y, z, z + 1,
                    water == null || water.exposed(x, y, z, Direction.DOWN, 1));
            if (up == 0) top(builder, x, x + 1, z, z + 1, nw, sw, se, ne,
                    water == null || water.exposed(x, y, z, Direction.UP, Math.min(Math.min(nw, ne), Math.min(sw, se)) - y));
            return;
        }
        for (int bits = mask; bits != 0; bits &= bits - 1) {
            int cell = Integer.numberOfTrailingZeros(bits), bit = 1 << cell;
            int sx = cell % 3, sz = cell / 3;
            float u0 = GRID[sx], u1 = GRID[sx + 1], v0 = GRID[sz], v1 = GRID[sz + 1];
            float x0 = x + u0, x1 = x + u1, z0 = z + v0, z1 = z + v1;
            float a = interpolate(nw, sw, se, ne, u0, v0), b = interpolate(nw, sw, se, ne, u0, v1);
            float c = interpolate(nw, sw, se, ne, u1, v1), d = interpolate(nw, sw, se, ne, u1, v0);
            builder.cell(x * 3 + sx, y, z * 3 + sz);
            if (((sz == 0 ? north : mask << 3) & bit) == 0) north(builder, x0, x1, y, a, d, z0,
                    water == null || (sz == 0 && water.exposed(x, y, z, Direction.NORTH, Math.max(a, d) - y)));
            if (((sz == 2 ? south : mask >>> 3) & bit) == 0) south(builder, x0, x1, y, b, c, z1,
                    water == null || (sz == 2 && water.exposed(x, y, z, Direction.SOUTH, Math.max(b, c) - y)));
            if (((sx == 0 ? west : mask << 1) & bit) == 0) west(builder, x0, y, a, b, z0, z1,
                    water == null || (sx == 0 && water.exposed(x, y, z, Direction.WEST, Math.max(a, b) - y)));
            if (((sx == 2 ? east : mask >>> 1) & bit) == 0) east(builder, x1, y, d, c, z0, z1,
                    water == null || (sx == 2 && water.exposed(x, y, z, Direction.EAST, Math.max(d, c) - y)));
            if ((down & bit) == 0) bottom(builder, x0, x1, y, z0, z1,
                    water == null || water.exposed(x, y, z, Direction.DOWN, 1));
            if ((up & bit) == 0) top(builder, x0, x1, z0, z1, a, b, c, d,
                    water == null || water.exposed(x, y, z, Direction.UP, Math.min(Math.min(a, b), Math.min(c, d)) - y));
        }
    }

    private static int maskAt(int x, int y, int z, short[] masks, Profile[] profiles, Profile profile) {
        // Halo is for water heights only: a volume must be closed before publication.
        if ((x | y | z) < 0 || x >= SIZE || y >= SIZE || z >= SIZE) return 0;
        int key = x | z << 4 | y << 8;
        if (profiles == null) return masks[key];
        return profiles[key] == profile ? solidMaskAt(key, masks) : 0;
    }

    private static int solidMaskAt(int key, short[] panes) {
        int pane = panes == null ? 0 : panes[key];
        return pane == 0 ? FULL : pane;
    }

    private static float interpolate(float nw, float sw, float se, float ne, float u, float v) {
        // Grid subdivisions follow the original NW-SE triangle diagonal and share exact border heights.
        if (u == 0) return lerp(nw, sw, v);
        if (u == 1) return lerp(ne, se, v);
        if (v == 0) return lerp(nw, ne, u);
        if (v == 1) return lerp(sw, se, u);
        return v >= u ? nw + (sw - nw) * v + (se - sw) * u : nw + (ne - nw) * u + (se - ne) * v;
    }

    private static float lerp(float a, float b, float t) {
        return t == 0 ? a : t == 1 ? b : a + (b - a) * t;
    }

    private static float waterCorner(Samples samples, int x, int y, int z, int owner) {
        float h0 = samples.waterHeight(x - 1, y, z - 1), h1 = samples.waterHeight(x, y, z - 1);
        float h2 = samples.waterHeight(x - 1, y, z), h3 = samples.waterHeight(x, y, z);
        int wet = (h0 > 0 ? 1 : 0) | (h1 > 0 ? 2 : 0) | (h2 > 0 ? 4 : 0) | (h3 > 0 ? 8 : 0);
        // Water at diagonally touching cells must not lift a disconnected corner. Use exactly
        // the same order for every incident cell in a connected component, including at seams.
        int connected = 1 << owner;
        int neighbors = adjacent(connected);
        connected |= neighbors & wet;
        connected |= adjacent(connected) & wet;
        int included = connected | (adjacent(connected) & ~wet);
        if ((connected & (connected - 1)) != 0) included |= ~wet;
        float weighted = 0;
        int weights = 0;
        for (int i = 0; i < 4; i++) {
            if ((included & (1 << i)) == 0) continue;
            float h = switch (i) { case 0 -> h0; case 1 -> h1; case 2 -> h2; default -> h3; };
            if (h >= 1) return 1;
            if (h < 0) continue;
            int weight = h >= .8f ? 10 : 1;
            weighted += weight * h;
            weights += weight;
        }
        return weighted / weights;
    }

    private static int adjacent(int mask) {
        return ((mask & 5) << 1) | ((mask & 10) >>> 1) | ((mask & 3) << 2) | ((mask & 12) >>> 2);
    }

    private static void north(OpticalMediumMesh.Builder b, float x0, float x1, float y, float left, float right, float z, boolean visible) {
        b.face(Direction.NORTH, visible, x0,y,z, x0,left,z, x1,right,z, x1,y,z);
    }

    private static void south(OpticalMediumMesh.Builder b, float x0, float x1, float y, float left, float right, float z, boolean visible) {
        b.face(Direction.SOUTH, visible, x0,y,z, x1,y,z, x1,right,z, x0,left,z);
    }

    private static void west(OpticalMediumMesh.Builder b, float x, float y, float near, float far, float z0, float z1, boolean visible) {
        b.face(Direction.WEST, visible, x,y,z0, x,y,z1, x,far,z1, x,near,z0);
    }

    private static void east(OpticalMediumMesh.Builder b, float x, float y, float near, float far, float z0, float z1, boolean visible) {
        b.face(Direction.EAST, visible, x,y,z0, x,near,z0, x,far,z1, x,y,z1);
    }

    private static void top(OpticalMediumMesh.Builder b, float x0, float x1, float z0, float z1,
            float nw, float sw, float se, float ne, boolean visible) {
        b.face(Direction.UP, visible, x0,nw,z0, x0,sw,z1, x1,se,z1, x1,ne,z0);
    }

    private static void bottom(OpticalMediumMesh.Builder b, float x0, float x1, float y, float z0, float z1, boolean visible) {
        b.face(Direction.DOWN, visible, x0,y,z0, x1,y,z0, x1,y,z1, x0,y,z1);
    }
}
