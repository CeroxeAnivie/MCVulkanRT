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
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials.Profile;

/** Compiles dielectric exteriors from block occupancy rather than culled raster quads. */
public final class OpticalMediumGeometry {
    private static final int SIZE = 16;
    private static final int SECTION_VOLUME = SIZE * SIZE * SIZE;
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
            return !state.isAir() && optics.forBlock(state) != null;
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
            Profile[] solids = null;
            short[] paneMasks = null;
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
            }
            Map<Profile, OpticalMediumMesh.Builder> meshes = new LinkedHashMap<>();
            for (int i = 0; i < candidates.size(); i++) {
                int key = candidates.getInt(i), x = key & 15, y = key >>> 8, z = (key >>> 4) & 15;
                Profile profile = solids == null ? null : solids[key];
                if (profile != null) {
                    boolean split = splitProfiles != null && splitProfiles.contains(profile);
                    emit(x, y, z, solidMaskAt(key, paneMasks), split, paneMasks, solids, profile,
                            meshes.computeIfAbsent(profile, ignored -> new OpticalMediumMesh.Builder()));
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

    private static int solidMask(BlockState state) {
        return OpticalBlockMaterials.isPane(state) ? OpticalBlockMaterials.paneMask(state) : FULL;
    }

    static int paneMask(boolean north, boolean south, boolean west, boolean east) {
        return (1 << 4) | (north ? 1 << 1 : 0) | (south ? 1 << 7 : 0) | (west ? 1 << 3 : 0) | (east ? 1 << 5 : 0);
    }

    private static void emit(int x, int y, int z, int mask, boolean split, short[] masks, Profile[] profiles,
            Profile profile, OpticalMediumMesh.Builder builder) {
        int north = maskAt(x, y, z - 1, masks, profiles, profile) >>> 6;
        int south = maskAt(x, y, z + 1, masks, profiles, profile) << 6;
        int west = maskAt(x - 1, y, z, masks, profiles, profile) >>> 2;
        int east = maskAt(x + 1, y, z, masks, profiles, profile) << 2;
        int down = maskAt(x, y - 1, z, masks, profiles, profile);
        int up = maskAt(x, y + 1, z, masks, profiles, profile);
        if (mask == FULL && up == FULL && down == FULL && (north & 7) == 7 && (south & 0x1c0) == 0x1c0
                && (west & 0x49) == 0x49 && (east & 0x124) == 0x124) return;
        float y1 = y + 1;
        if (!split) {
            builder.cell(x * 3 + 1, y, z * 3 + 1);
            if (north == 0) north(builder, x, x + 1, y, y1, z);
            if (south == 0) south(builder, x, x + 1, y, y1, z + 1);
            if (west == 0) west(builder, x, y, y1, z, z + 1);
            if (east == 0) east(builder, x + 1, y, y1, z, z + 1);
            if (down == 0) bottom(builder, x, x + 1, y, z, z + 1);
            if (up == 0) top(builder, x, x + 1, z, z + 1, y1);
            return;
        }
        for (int bits = mask; bits != 0; bits &= bits - 1) {
            int cell = Integer.numberOfTrailingZeros(bits), bit = 1 << cell;
            int sx = cell % 3, sz = cell / 3;
            float u0 = GRID[sx], u1 = GRID[sx + 1], v0 = GRID[sz], v1 = GRID[sz + 1];
            float x0 = x + u0, x1 = x + u1, z0 = z + v0, z1 = z + v1;
            builder.cell(x * 3 + sx, y, z * 3 + sz);
            if (((sz == 0 ? north : mask << 3) & bit) == 0) north(builder, x0, x1, y, y1, z0);
            if (((sz == 2 ? south : mask >>> 3) & bit) == 0) south(builder, x0, x1, y, y1, z1);
            if (((sx == 0 ? west : mask << 1) & bit) == 0) west(builder, x0, y, y1, z0, z1);
            if (((sx == 2 ? east : mask >>> 1) & bit) == 0) east(builder, x1, y, y1, z0, z1);
            if ((down & bit) == 0) bottom(builder, x0, x1, y, z0, z1);
            if ((up & bit) == 0) top(builder, x0, x1, z0, z1, y1);
        }
    }

    private static int maskAt(int x, int y, int z, short[] masks, Profile[] profiles, Profile profile) {
        // Keep section volumes closed before publication.
        if ((x | y | z) < 0 || x >= SIZE || y >= SIZE || z >= SIZE) return 0;
        int key = x | z << 4 | y << 8;
        return profiles[key] == profile ? solidMaskAt(key, masks) : 0;
    }

    private static int solidMaskAt(int key, short[] panes) {
        int pane = panes == null ? 0 : panes[key];
        return pane == 0 ? FULL : pane;
    }

    private static void north(OpticalMediumMesh.Builder b, float x0, float x1, float y, float y1, float z) {
        b.face(x0,y,z, x0,y1,z, x1,y1,z, x1,y,z);
    }

    private static void south(OpticalMediumMesh.Builder b, float x0, float x1, float y, float y1, float z) {
        b.face(x0,y,z, x1,y,z, x1,y1,z, x0,y1,z);
    }

    private static void west(OpticalMediumMesh.Builder b, float x, float y, float y1, float z0, float z1) {
        b.face(x,y,z0, x,y,z1, x,y1,z1, x,y1,z0);
    }

    private static void east(OpticalMediumMesh.Builder b, float x, float y, float y1, float z0, float z1) {
        b.face(x,y,z0, x,y1,z0, x,y1,z1, x,y,z1);
    }

    private static void top(OpticalMediumMesh.Builder b, float x0, float x1, float z0, float z1,
            float y1) {
        b.face(x0,y1,z0, x0,y1,z1, x1,y1,z1, x1,y1,z0);
    }

    private static void bottom(OpticalMediumMesh.Builder b, float x0, float x1, float y, float z0, float z1) {
        b.face(x0,y,z0, x1,y,z0, x1,y,z1, x0,y,z1);
    }
}
