package top.ceroxe.mcvulkanrt.trailer;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/**
 * Constructs an architecturally detailed 4-theater MCVulkanRT Trailer Studio world
 * engineered specifically to showcase RTXPT hardware shadows, sun penumbra, physical water
 * refraction/absorption, stained-glass & custom-IOR caustics, rain specular reflections,
 * colored dynamic lights, and high-speed DLSS 2x flight.
 *
 * Strictly isolated inside src/gametest so production mod artifacts remain untouched.
 */
public final class TrailerWorldBuilder {
    public static final int BASE_Y = 63;

    // Theater origin anchors (world coordinates)
    public static final int COURTYARD_X = 0, COURTYARD_Z = 0;
    public static final int LAGOON_X = 96, LAGOON_Z = 0;
    public static final int CATHEDRAL_X = 0, CATHEDRAL_Z = 112;
    public static final int STREET_X = 96, STREET_Z = 112;
    public static final int CAVERN_X = 148, CAVERN_Z = 112;
    public static final int VISTA_X = 96, VISTA_Z = 188;

    private static final Gson JSON = new Gson();
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS;

    private TrailerWorldBuilder() {}

    /** Build all architectural theaters and surrounding horizon ridges in the overworld. */
    public static void buildAll(MinecraftServer server) {
        long started = System.nanoTime();
        var commands = server.getCommands();
        var source = server.createCommandSourceStack();
        for (String rule : List.of(
                "gamerule minecraft:advance_time false",
                "gamerule minecraft:advance_weather false",
                "gamerule minecraft:random_tick_speed 0",
                "gamerule minecraft:spawn_mobs false",
                "gamerule minecraft:command_block_output false",
                "gamerule minecraft:send_command_feedback false",
                "gamerule minecraft:block_drops false",
                "gamerule minecraft:entity_drops false",
                "gamerule minecraft:mob_drops false",
                "gamemode spectator @a",
                "kill @e[type=!minecraft:player]"
        )) {
            commands.performPrefixedCommand(source, rule);
        }

        ServerLevel level = server.overworld();
        prepareFoundation(level);
        buildTerrain(level);
        buildColonnadeCourtyard(level);
        buildOpticalLagoon(level);
        buildChiaroscuroCathedral(level);
        buildRainStreet(level);
        buildDynamicLightCavern(level);
        buildScenicOverlook(level);

        MCVulkanRTClient.LOG.info("TRAILER_WORLD_BUILT: elapsedMs={}, theaters=4+grotto+citadel",
                (System.nanoTime() - started) / 1_000_000L);
    }

    /** Create the studio ground slab; the surrounding alpine ring is sculpted separately in buildTerrain. */
    private static void prepareFoundation(ServerLevel level) {
        fill(level, -24, BASE_Y - 10, -24, 220, BASE_Y - 1, 282, Blocks.STONE.defaultBlockState());
        fill(level, -24, BASE_Y, -24, 220, BASE_Y, 282, Blocks.GRASS_BLOCK.defaultBlockState());
        fill(level, -24, BASE_Y + 1, -24, 220, BASE_Y + 34, 282, Blocks.AIR.defaultBlockState());

        // Sanity probe: the infinite superflat ground must sit exactly on BASE_Y outside the studio slab,
        // otherwise every theater would float above a visible void edge again.
        int probeX = TERRAIN_X1 + 40;
        int probeZ = TERRAIN_Z1 + 40;
        String ground = level.getBlockState(new BlockPos(probeX, BASE_Y, probeZ)).getBlock().getName().getString();
        String above = level.getBlockState(new BlockPos(probeX, BASE_Y + 1, probeZ)).getBlock().getName().getString();
        MCVulkanRTClient.LOG.info("TRAILER_GROUND_PROBE: at=({},{}) baseY={} ground={} above={}",
                probeX, probeZ, BASE_Y, ground, above);
    }

    // =========================================================================
    // SURROUNDING ALPINE TERRAIN
    // A distance-driven heightfield rings the studio: meadows and rolling foothills hug the theaters,
    // layered mountains close every horizon, and the sun corridors along the X axis stay low so the
    // staged sun angles (12.8 deg morning, 6.8 deg evening) still reach the courtyard, cathedral and street.
    // =========================================================================

    /** Theater footprints that stay perfectly flat on BASE_Y; terrain never intrudes. */
    private static final int[][] STUDIO_RECTS = {
            {-10, -10, 52, 58},     // Colonnade courtyard + sanctuary trees
            {90, -10, 160, 54},     // Optical lagoon, cliff bluff and cascade
            {-10, 104, 44, 164},    // Chiaroscuro cathedral
            {92, 104, 138, 184},    // Rain street + clocktower
            {142, 104, 190, 160},   // Dynamic light cavern
            {88, 180, 216, 258},    // Scenic overlook, aqueduct and citadel
    };

    private static final int TERRAIN_X0 = -100, TERRAIN_X1 = 400, TERRAIN_Z0 = -160, TERRAIN_Z1 = 460;
    private static final int LAKE_X = 172, LAKE_Z = 306, LAKE_RX = 34, LAKE_RZ = 22, LAKE_LEVEL = 4;

    private static void buildTerrain(ServerLevel level) {
        int w = TERRAIN_X1 - TERRAIN_X0 + 1;
        int d = TERRAIN_Z1 - TERRAIN_Z0 + 1;
        int[][] h = new int[w][d];
        boolean[][] lake = new boolean[w][d];
        for (int ix = 0; ix < w; ix++) {
            for (int iz = 0; iz < d; iz++) {
                h[ix][iz] = terrainHeight(TERRAIN_X0 + ix, TERRAIN_Z0 + iz);
            }
        }
        carveValleyLake(h, lake);

        for (int ix = 0; ix < w; ix++) {
            int x = TERRAIN_X0 + ix;
            for (int iz = 0; iz < d; iz++) {
                int z = TERRAIN_Z0 + iz;
                int hh = h[ix][iz];
                if (hh <= 0 && !lake[ix][iz]) continue;
                int slope = slopeAt(h, ix, iz);
                for (int dy = 1; dy <= hh; dy++) {
                    set(level, x, BASE_Y + dy, z, terrainBlock(x, z, dy, hh, slope));
                }
                if (lake[ix][iz]) {
                    for (int dy = hh + 1; dy <= LAKE_LEVEL; dy++) {
                        set(level, x, BASE_Y + dy, z, Blocks.WATER.defaultBlockState());
                    }
                }
            }
        }

        decorateTerrain(level, h, lake);
        buildMegalithCircle(level, h, 186, 62, 11);
        buildWatchtower(level, 238, 210, 16, Blocks.SMOOTH_QUARTZ.defaultBlockState(),
                Blocks.DEEPSLATE_BRICKS.defaultBlockState(), BASE_Y + heightAt(h, 238, 210));
        MCVulkanRTClient.LOG.info("TRAILER_TERRAIN_BUILT: region=[{},{}]x[{},{}]", TERRAIN_X0, TERRAIN_X1, TERRAIN_Z0, TERRAIN_Z1);
    }

    /** Distance from the nearest studio footprint; 0 inside the protected rectangles. */
    private static double studioDistance(int x, int z) {
        double best = Double.MAX_VALUE;
        for (int[] r : STUDIO_RECTS) {
            double dx = Math.max(Math.max(r[0] - x, 0), x - r[2]);
            double dz = Math.max(Math.max(r[1] - z, 0), z - r[3]);
            double dist = Math.hypot(dx, dz);
            if (dist < best) best = dist;
        }
        return best;
    }

    private static int terrainHeight(int x, int z) {
        double d = studioDistance(x, z);
        if (d <= 0.0) return 0;
        double profile;
        if (d < 36.0) {
            profile = 7.0 * smooth(d / 36.0);
        } else if (d < 100.0) {
            profile = 7.0 + 26.0 * smooth((d - 36.0) / 64.0);
        } else {
            profile = 33.0 + 50.0 * smooth(Math.min(1.0, (d - 100.0) / 150.0));
        }
        double ridge = 1.0 - Math.abs(2.0 * valueNoise(x * 0.017, z * 0.017, 11) - 1.0);
        double mid = valueNoise(x * 0.045, z * 0.045, 23);
        double fine = valueNoise(x * 0.12, z * 0.12, 37);
        double shape = 0.30 + 0.80 * ridge * ridge + 0.30 * mid + 0.10 * fine;
        double height = Math.min(profile * shape, 92.0);
        height = Math.min(height, sunCorridorCap(x, z));
        return (int) Math.round(Math.max(0.0, height));
    }

    /**
     * The sun travels strictly in the X-Y plane, so only terrain at the same Z can shadow a theater.
     * Cap those corridors so the staged sun elevations still light the courtyard, cathedral and street.
     */
    private static double sunCorridorCap(int x, int z) {
        if (z >= -16 && z <= 66) {
            // Courtyard + lagoon band: shot 03 starts at a 12.8 deg eastern sun, shot 02 at 34.5 deg.
            if (x > 46) return 0.16 * (x - 20) + 3.0;
            if (x < -8) return 0.08 * (-8 - x) + 3.0;
        } else if (z >= 98 && z <= 186) {
            // Cathedral + street band: shot 06 ends on a 6.8 deg western sun.
            if (x < 92) return 0.08 * (92 - x) + 3.0;
        }
        return Double.MAX_VALUE;
    }

    private static void carveValleyLake(int[][] h, boolean[][] lake) {
        for (int ix = 0; ix < h.length; ix++) {
            int x = TERRAIN_X0 + ix;
            for (int iz = 0; iz < h[ix].length; iz++) {
                int z = TERRAIN_Z0 + iz;
                double ex = (x - LAKE_X) / (double) LAKE_RX;
                double ez = (z - LAKE_Z) / (double) LAKE_RZ;
                double r = Math.hypot(ex, ez);
                if (r > 1.5 || studioDistance(x, z) <= 0.0) continue;
                if (r <= 1.0) {
                    int floor = (int) Math.round(1.0 + 2.0 * (1.0 - r * r));
                    h[ix][iz] = Math.max(1, Math.min(h[ix][iz], floor));
                    lake[ix][iz] = true;
                } else {
                    h[ix][iz] = Math.max(h[ix][iz], LAKE_LEVEL + 2 + (int) Math.round((1.5 - r) * 6.0));
                }
            }
        }
    }

    private static BlockState terrainBlock(int x, int z, int dy, int height, int slope) {
        int roll = hash(x, dy, z);
        if (dy == height) {
            if (height >= 56) return Blocks.SNOW_BLOCK.defaultBlockState();
            if (slope >= 3) return (roll % 3 == 0)
                    ? Blocks.ANDESITE.defaultBlockState()
                    : Blocks.STONE.defaultBlockState();
            return (roll % 6 == 0)
                    ? Blocks.MOSS_BLOCK.defaultBlockState()
                    : Blocks.GRASS_BLOCK.defaultBlockState();
        }
        if (dy >= height - 2 && slope < 3 && height < 56) {
            return Blocks.DIRT.defaultBlockState();
        }
        return switch (roll % 14) {
            case 0, 1 -> Blocks.ANDESITE.defaultBlockState();
            case 2 -> Blocks.COBBLESTONE.defaultBlockState();
            case 3 -> Blocks.TUFF.defaultBlockState();
            case 4 -> Blocks.GRAVEL.defaultBlockState();
            default -> Blocks.STONE.defaultBlockState();
        };
    }

    private static void decorateTerrain(ServerLevel level, int[][] h, boolean[][] lake) {
        // Jittered-grid forests: spruce on the slopes, cherry and oak in the foothills.
        for (int gx = TERRAIN_X0; gx <= TERRAIN_X1; gx += 7) {
            for (int gz = TERRAIN_Z0; gz <= TERRAIN_Z1; gz += 7) {
                int x = gx + Math.floorMod(hash(gx, 3, gz), 6);
                int z = gz + Math.floorMod(hash(gx, 5, gz), 6);
                if (x < TERRAIN_X0 || x > TERRAIN_X1 || z < TERRAIN_Z0 || z > TERRAIN_Z1) continue;
                int ix = x - TERRAIN_X0, iz = z - TERRAIN_Z0;
                if (lake[ix][iz]) continue;
                int hh = h[ix][iz];
                if (hh <= 0 || hh > 46 || slopeAt(h, ix, iz) >= 3) continue;
                if (valueNoise(x * 0.028, z * 0.028, 51) < 0.40) continue;
                int pick = Math.floorMod(hash(x, 9, z), 6);
                TreeKind kind = hh > 20
                        ? TreeKind.SPRUCE
                        : switch (pick) {
                            case 0 -> TreeKind.CHERRY;
                            case 1, 2 -> TreeKind.SPRUCE;
                            default -> TreeKind.OAK;
                        };
                buildSculptedTree(level, x, BASE_Y + hh + 1, z, 6 + Math.floorMod(hash(x, 11, z), 4), kind);
            }
        }
        // Meadow flowers, tall grass and mossy boulders so the foothills never read as a bare plane.
        for (int x = TERRAIN_X0; x <= TERRAIN_X1; x++) {
            for (int z = TERRAIN_Z0; z <= TERRAIN_Z1; z++) {
                int ix = x - TERRAIN_X0, iz = z - TERRAIN_Z0;
                int hh = h[ix][iz];
                if (hh <= 0 || hh > 12 || lake[ix][iz]) continue;
                int top = BASE_Y + hh + 1;
                int roll = Math.floorMod(hash(x, 13, z), 23);
                if (roll <= 2) {
                    set(level, x, top, z, switch (roll) {
                        case 0 -> Blocks.POPPY.defaultBlockState();
                        case 1 -> Blocks.DANDELION.defaultBlockState();
                        default -> Blocks.SHORT_GRASS.defaultBlockState();
                    });
                } else if (roll == 3 && hh >= 1 && hh <= 24) {
                    set(level, x, top, z, Blocks.MOSSY_COBBLESTONE.defaultBlockState());
                    set(level, x + 1, top, z, Blocks.COBBLESTONE.defaultBlockState());
                    set(level, x, top, z + 1, Blocks.ANDESITE.defaultBlockState());
                }
            }
        }
    }

    private static void buildMegalithCircle(ServerLevel level, int[][] h, int cx, int cz, int radius) {
        int[] px = new int[9];
        int[] pz = new int[9];
        int[] ph = new int[9];
        for (int i = 0; i < 9; i++) {
            double a = i * (Math.PI * 2.0 / 9.0);
            px[i] = cx + (int) Math.round(Math.cos(a) * radius);
            pz[i] = cz + (int) Math.round(Math.sin(a) * radius);
            ph[i] = 5 + (i % 3);
            int base = heightAt(h, px[i], pz[i]);
            if (base <= 0) continue;
            for (int dy = 1; dy <= ph[i]; dy++) {
                set(level, px[i], BASE_Y + base + dy, pz[i],
                        dy == ph[i] ? Blocks.MOSSY_STONE_BRICKS.defaultBlockState() : weatheredStone(px[i] + dy + pz[i]));
            }
        }
        // Trilithon lintels across every third pair of uprights.
        for (int i = 0; i < 9; i += 3) {
            int j = (i + 1) % 9;
            int base = Math.max(heightAt(h, px[i], pz[i]), heightAt(h, px[j], pz[j]));
            if (base <= 0) continue;
            int y = BASE_Y + base + Math.max(ph[i], ph[j]) + 1;
            int steps = Math.max(Math.abs(px[j] - px[i]), Math.abs(pz[j] - pz[i]));
            for (int s = 0; s <= steps; s++) {
                int x = px[i] + (px[j] - px[i]) * s / Math.max(1, steps);
                int z = pz[i] + (pz[j] - pz[i]) * s / Math.max(1, steps);
                set(level, x, y, z, Blocks.STONE_BRICKS.defaultBlockState());
            }
        }
        int altar = heightAt(h, cx, cz);
        if (altar > 0) {
            fill(level, cx - 1, BASE_Y + altar + 1, cz - 1, cx + 1, BASE_Y + altar + 1, cz + 1,
                    Blocks.POLISHED_DEEPSLATE.defaultBlockState());
            set(level, cx, BASE_Y + altar + 2, cz, Blocks.LANTERN.defaultBlockState());
        }
    }

    private static int heightAt(int[][] h, int x, int z) {
        int ix = x - TERRAIN_X0, iz = z - TERRAIN_Z0;
        if (ix < 0 || iz < 0 || ix >= h.length || iz >= h[ix].length) return 0;
        return h[ix][iz];
    }

    private static int slopeAt(int[][] h, int ix, int iz) {
        int c = h[ix][iz];
        int best = 0;
        if (ix > 0) best = Math.max(best, Math.abs(h[ix - 1][iz] - c));
        if (ix < h.length - 1) best = Math.max(best, Math.abs(h[ix + 1][iz] - c));
        if (iz > 0) best = Math.max(best, Math.abs(h[ix][iz - 1] - c));
        if (iz < h[ix].length - 1) best = Math.max(best, Math.abs(h[ix][iz + 1] - c));
        return best;
    }

    private static double smooth(double t) {
        double c = Math.max(0.0, Math.min(1.0, t));
        return c * c * (3.0 - 2.0 * c);
    }

    private static double valueNoise(double x, double z, int seed) {
        int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
        double fx = x - x0, fz = z - z0;
        double u = fx * fx * (3.0 - 2.0 * fx);
        double v = fz * fz * (3.0 - 2.0 * fz);
        double a = unitHash(x0, z0, seed), b = unitHash(x0 + 1, z0, seed);
        double c = unitHash(x0, z0 + 1, seed), d = unitHash(x0 + 1, z0 + 1, seed);
        return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
    }

    private static double unitHash(int x, int z, int seed) {
        return (hash(x, seed, z) % 100000) / 100000.0;
    }

    // =========================================================================
    // THEATER 1: Sunlit Colonnade Sanctuary & Sun-Penumbra Grove (x=0..42, z=0..46)
    // Used for: Shot 02 (RT OFF -> ON Drop Reveal) & Shot 03 (7s Sun Penumbra Timelapse)
    // =========================================================================
    private static void buildColonnadeCourtyard(ServerLevel level) {
        int ox = COURTYARD_X, oz = COURTYARD_Z;
        BlockState quartz = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState pillar = Blocks.QUARTZ_PILLAR.defaultBlockState();
        BlockState slate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState bricks = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState tuff = Blocks.TUFF_BRICKS.defaultBlockState();
        BlockState hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);
        BlockState chain = Blocks.IRON_CHAIN.defaultBlockState();

        // Geometric sunlit stone plaza with subtle weathering so light & penumbra read razor-sharp
        for (int x = ox; x <= ox + 40; x++) {
            for (int z = oz; z <= oz + 40; z++) {
                int lx = x - ox, lz = z - oz;
                boolean border = lx <= 1 || lx >= 39 || lz <= 1 || lz >= 39;
                boolean gridLine = (lx % 6 == 0) || (lz % 6 == 0);
                BlockState floor;
                if (border) {
                    floor = bricks;
                } else if (gridLine) {
                    floor = slate;
                } else {
                    floor = (hash(x, 0, z) % 7 == 0) ? Blocks.QUARTZ_BLOCK.defaultBlockState() : quartz;
                }
                set(level, x, BASE_Y, z, floor);
            }
        }

        // Shallow central reflecting mirror pool (8x22) with glowing underwater prismarine strip
        fill(level, ox + 16, BASE_Y - 2, oz + 9, ox + 24, BASE_Y - 2, oz + 31, slate);
        fill(level, ox + 17, BASE_Y - 1, oz + 10, ox + 23, BASE_Y - 1, oz + 30, Blocks.PRISMARINE_BRICKS.defaultBlockState());
        for (int z = oz + 12; z <= oz + 28; z += 4) {
            set(level, ox + 20, BASE_Y - 1, z, Blocks.SEA_LANTERN.defaultBlockState());
        }
        fill(level, ox + 17, BASE_Y, oz + 10, ox + 23, BASE_Y, oz + 30, Blocks.WATER.defaultBlockState());
        for (int z = oz + 9; z <= oz + 31; z++) {
            set(level, ox + 16, BASE_Y, z, slate);
            set(level, ox + 24, BASE_Y, z, slate);
        }
        for (int x = ox + 16; x <= ox + 24; x++) {
            set(level, x, BASE_Y, oz + 9, slate);
            set(level, x, BASE_Y, oz + 31, slate);
        }

        // Twin grand colonnades (x=8 & x=32) with stepped bases, capitals, and suspended lanterns
        for (int sideX : new int[]{ox + 8, ox + 32}) {
            int inward = (sideX == ox + 8) ? 1 : -1;
            for (int z = oz + 6; z <= oz + 34; z += 4) {
                set(level, sideX, BASE_Y + 1, z, slate);
                set(level, sideX - inward, BASE_Y + 1, z, tuff);
                for (int y = BASE_Y + 2; y <= BASE_Y + 10; y++) {
                    set(level, sideX, y, z, pillar);
                }
                set(level, sideX, BASE_Y + 11, z, slate);
                set(level, sideX + inward, BASE_Y + 11, z, quartz);
                if ((z - oz) % 8 == 6) {
                    // Low garden planter & hanging chain lantern
                    set(level, sideX + inward, BASE_Y + 1, z, slate);
                    set(level, sideX + inward, BASE_Y + 2, z, Blocks.LANTERN.defaultBlockState());
                } else {
                    set(level, sideX + inward, BASE_Y + 10, z, chain);
                    set(level, sideX + inward, BASE_Y + 9, z, hangingLantern);
                }
            }
            fill(level, sideX, BASE_Y + 11, oz + 6, sideX, BASE_Y + 11, oz + 34, slate);
            fill(level, sideX, BASE_Y + 12, oz + 6, sideX, BASE_Y + 12, oz + 34, quartz);
        }

        // Overhead rhythmic pergola ribs + triumphal arched crossbeams -> hypnotic sweeping sun-penumbra bars!
        for (int z = oz + 8; z <= oz + 32; z += 3) {
            BlockState rib = weatheredStone(z);
            fill(level, ox + 8, BASE_Y + 12, z, ox + 15, BASE_Y + 12, z, rib);
            fill(level, ox + 25, BASE_Y + 12, z, ox + 32, BASE_Y + 12, z, rib);
            if ((z - oz) % 6 == 2) {
                fill(level, ox + 15, BASE_Y + 13, z, ox + 25, BASE_Y + 13, z, quartz);
                set(level, ox + 16, BASE_Y + 12, z, slate);
                set(level, ox + 24, BASE_Y + 12, z, slate);
            }
        }

        // Rear monumental triple-arched sanctuary wall (z = 38..39) with stained-glass transoms
        fill(level, ox + 4, BASE_Y + 1, oz + 38, ox + 36, BASE_Y + 14, oz + 39, bricks);
        fill(level, ox + 3, BASE_Y + 15, oz + 38, ox + 37, BASE_Y + 15, oz + 39, quartz);
        for (int archX : new int[]{ox + 10, ox + 20, ox + 30}) {
            fill(level, archX - 2, BASE_Y + 1, oz + 38, archX + 2, BASE_Y + 8, oz + 39, Blocks.AIR.defaultBlockState());
            fill(level, archX - 1, BASE_Y + 9, oz + 38, archX + 1, BASE_Y + 10, oz + 39, Blocks.AIR.defaultBlockState());
            set(level, archX, BASE_Y + 11, oz + 38, Blocks.STAINED_GLASS.pick(DyeColor.LIGHT_BLUE).defaultBlockState());
            set(level, archX, BASE_Y + 11, oz + 39, Blocks.STAINED_GLASS.pick(DyeColor.LIGHT_BLUE).defaultBlockState());
        }

        // Sculpted oak & cherry blossom trees flanking the sanctuary for delicate cutout foliage shadows
        buildSculptedTree(level, ox + 3, BASE_Y + 1, oz + 12, 7, TreeKind.OAK);
        buildSculptedTree(level, ox + 37, BASE_Y + 1, oz + 14, 8, TreeKind.CHERRY);
        buildSculptedTree(level, ox + 4, BASE_Y + 1, oz + 28, 8, TreeKind.CHERRY);
        buildSculptedTree(level, ox + 36, BASE_Y + 1, oz + 30, 7, TreeKind.OAK);
        buildSculptedTree(level, ox + 12, BASE_Y + 1, oz + 46, 9, TreeKind.OAK);
        buildSculptedTree(level, ox + 28, BASE_Y + 1, oz + 47, 8, TreeKind.CHERRY);

        // Low flowering azalea & moss planters along outer terrace edges
        for (int z = oz + 8; z <= oz + 32; z += 8) {
            set(level, ox + 4, BASE_Y, z, Blocks.MOSS_BLOCK.defaultBlockState());
            set(level, ox + 4, BASE_Y + 1, z, Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
            set(level, ox + 36, BASE_Y, z + 2, Blocks.MOSS_BLOCK.defaultBlockState());
            set(level, ox + 36, BASE_Y + 1, z + 2, Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
        }
    }

    // =========================================================================
    // THEATER 2: Sunken Temple Optical Lagoon & Cascade (x=96..158, z=0..56)
    // Used for: Shot 04 (Physical Water Optics, Snell Refraction, Beer-Lambert Depth, Dive)
    // =========================================================================
    private static void buildOpticalLagoon(ServerLevel level) {
        int ox = LAGOON_X, oz = LAGOON_Z;
        BlockState sand = Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        BlockState cutSand = Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState prismarine = Blocks.PRISMARINE_BRICKS.defaultBlockState();
        BlockState darkPris = Blocks.DARK_PRISMARINE.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState seaLantern = Blocks.SEA_LANTERN.defaultBlockState();
        BlockState quartzPillar = Blocks.QUARTZ_PILLAR.defaultBlockState();

        // Carve stepped coastal cove: shallow golden sand (depth 1-2) -> mid turquoise (depth 4) -> deep teal (depth 8)
        for (int x = ox + 2; x <= ox + 48; x++) {
            for (int z = oz + 4; z <= oz + 44; z++) {
                int lx = x - ox, lz = z - oz;
                double nx = (lx - 25.0) / 22.5;
                double nz = (lz - 24.0) / 19.5;
                double r2 = nx * nx + nz * nz;
                if (r2 > 1.0) continue;

                int depth;
                if (lx < 16) depth = 2;
                else if (lx < 26) depth = 4;
                else if (lx < 36) depth = 6;
                else depth = 8;
                int edgeDepth = Math.max(1, (int) Math.round((1.0 - Math.sqrt(r2)) * 9.5));
                depth = Math.min(depth, edgeDepth);

                int floorY = BASE_Y - depth;
                boolean checker = ((x >> 1) + (z >> 1)) % 2 == 0;
                BlockState floor = (depth <= 2)
                        ? (checker ? sand : cutSand)
                        : (depth <= 5 ? (checker ? sand : prismarine) : (checker ? prismarine : darkPris));
                set(level, x, floorY - 1, z, Blocks.STONE.defaultBlockState());
                set(level, x, floorY, z, floor);
                for (int y = floorY + 1; y <= BASE_Y; y++) {
                    set(level, x, y, z, water);
                }
                if (depth >= 6 && lx % 8 == 0 && lz % 8 == 0) {
                    set(level, x, floorY, z, seaLantern);
                }
            }
        }

        // Sunken Ancient Temple Ruins submerged underwater (x=ox+29..ox+39, z=oz+18..oz+30)!
        // Creates dramatic refracted geometry from above and a magical underwater temple upon diving!
        for (int[] col : new int[][]{
                {ox + 30, oz + 20, 4}, {ox + 30, oz + 28, 5},
                {ox + 36, oz + 20, 6}, {ox + 36, oz + 28, 6},
                {ox + 40, oz + 22, 5}, {ox + 40, oz + 26, 4}
        }) {
            int cx = col[0], cz = col[1], h = col[2];
            int baseY = BASE_Y - 7;
            set(level, cx, baseY, cz, Blocks.SMOOTH_QUARTZ.defaultBlockState());
            for (int dy = 1; dy <= h; dy++) {
                set(level, cx, baseY + dy, cz, quartzPillar);
            }
        }
        // Submerged temple architrave lintel + glowing underwater sea-lantern altar
        fill(level, ox + 36, BASE_Y - 1, oz + 20, ox + 36, BASE_Y - 1, oz + 28, Blocks.SMOOTH_QUARTZ.defaultBlockState());
        set(level, ox + 34, BASE_Y - 6, oz + 24, Blocks.DARK_PRISMARINE.defaultBlockState());
        set(level, ox + 34, BASE_Y - 5, oz + 24, seaLantern);
        set(level, ox + 38, BASE_Y - 7, oz + 24, seaLantern);

        // Sunlit sandstone boardwalk + waterlogged step along west shore
        for (int z = oz + 12; z <= oz + 36; z++) {
            set(level, ox + 5, BASE_Y, z, sand);
            set(level, ox + 6, BASE_Y, z, Blocks.SMOOTH_SANDSTONE_SLAB.defaultBlockState()
                    .setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                    .setValue(SlabBlock.WATERLOGGED, true));
        }

        // Graceful arched sandstone footbridge spanning the lagoon at x = ox+21..24
        for (int z = oz + 4; z <= oz + 44; z++) {
            double t = (z - (oz + 24.0)) / 18.0;
            int archY = BASE_Y + 1 + (int) Math.round(Math.max(0.0, 1.0 - t * t) * 4.5);
            for (int bx = ox + 21; bx <= ox + 24; bx++) {
                set(level, bx, archY, z, cutSand);
                if (bx == ox + 21 || bx == ox + 24) {
                    if (z % 4 == 0) {
                        set(level, bx, archY + 1, z, Blocks.SANDSTONE_WALL.defaultBlockState());
                        if (z % 8 == 0) set(level, bx, archY + 2, z, Blocks.LANTERN.defaultBlockState());
                    }
                }
            }
        }

        // Elevated cliff bluff on east shore (x=ox+44..55) with multi-tiered sloped waterfall cascade
        for (int x = ox + 44; x <= ox + 55; x++) {
            for (int z = oz + 13; z <= oz + 35; z++) {
                int cliffH = 8 + (int) Math.round(2.5 * Math.sin((z - oz) * 0.22));
                for (int dy = 1; dy <= cliffH; dy++) {
                    BlockState s = (dy == cliffH)
                            ? Blocks.GRASS_BLOCK.defaultBlockState()
                            : (hash(x, dy, z) % 4 == 0 ? Blocks.MOSSY_STONE_BRICKS.defaultBlockState() : Blocks.STONE.defaultBlockState());
                    set(level, x, BASE_Y + dy, z, s);
                }
            }
        }
        // Waterfall channel & sloped flowing cascade sheet
        fill(level, ox + 43, BASE_Y + 7, oz + 21, ox + 49, BASE_Y + 12, oz + 27, Blocks.AIR.defaultBlockState());
        fill(level, ox + 43, BASE_Y + 6, oz + 22, ox + 48, BASE_Y + 6, oz + 26, Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        fill(level, ox + 45, BASE_Y + 7, oz + 22, ox + 48, BASE_Y + 7, oz + 26, water);
        for (int z = oz + 22; z <= oz + 26; z++) {
            set(level, ox + 44, BASE_Y + 7, z, water.setValue(LiquidBlock.LEVEL, 2));
            set(level, ox + 43, BASE_Y + 7, z, water.setValue(LiquidBlock.LEVEL, 4));
            for (int y = BASE_Y + 1; y <= BASE_Y + 6; y++) {
                set(level, ox + 43, y, z, water.setValue(LiquidBlock.LEVEL, 8));
            }
        }

        // Coastal greenery & cherry/oak silhouettes
        buildSculptedTree(level, ox + 49, BASE_Y + 10, oz + 17, 6, TreeKind.OAK);
        buildSculptedTree(level, ox + 50, BASE_Y + 10, oz + 31, 7, TreeKind.CHERRY);
        buildSculptedTree(level, ox + 4, BASE_Y + 1, oz + 8, 6, TreeKind.OAK);
        buildSculptedTree(level, ox + 5, BASE_Y + 1, oz + 39, 7, TreeKind.CHERRY);
    }

    // =========================================================================
    // THEATER 3: Chiaroscuro Cathedral of Optics (x=0..34, z=112..156)
    // Used for: Shot 01 (Ethereal Intro) & Shot 05 (Stained Glass + Custom IOR Caustics)
    // =========================================================================
    private static void buildChiaroscuroCathedral(ServerLevel level) {
        int ox = CATHEDRAL_X, oz = CATHEDRAL_Z;
        int w = 34, l = 44, h = 21;
        BlockState darkBrick = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState darkPolished = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState blackstone = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        BlockState lightAisle = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState chain = Blocks.IRON_CHAIN.defaultBlockState();
        BlockState hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);

        // Sealed dark Gothic shell (zero stray sky leaks -> dramatic Caravaggio shadow floor)
        fill(level, ox, BASE_Y, oz, ox + w, BASE_Y + h, oz + l, darkBrick);
        fill(level, ox + 1, BASE_Y + 1, oz + 1, ox + w - 1, BASE_Y + h - 1, oz + l - 1, air);

        // Dark polished floor + pale central caustic-receiving marble nave (x = ox+10..ox+24)
        for (int x = ox + 1; x <= ox + w - 1; x++) {
            for (int z = oz + 1; z <= oz + l - 1; z++) {
                boolean aisle = (x >= ox + 10 && x <= ox + 24 && z >= oz + 5 && z <= oz + l - 5);
                boolean border = aisle && (x == ox + 10 || x == ox + 24 || z % 6 == 0);
                set(level, x, BASE_Y, z, aisle ? (border ? blackstone : lightAisle) : darkPolished);
            }
        }

        // Ribbed Gothic nave pillars, pointed ceiling vault ribs & suspended wrought-iron chandeliers
        int cx = ox + w / 2;
        for (int z = oz + 6; z <= oz + l - 6; z += 6) {
            for (int y = BASE_Y + 1; y <= BASE_Y + h - 2; y++) {
                set(level, ox + 7, y, z, blackstone);
                set(level, ox + w - 7, y, z, blackstone);
            }
            // Stepped plinths & capitals
            set(level, ox + 8, BASE_Y + 1, z, darkPolished);
            set(level, ox + w - 8, BASE_Y + 1, z, darkPolished);
            set(level, ox + 8, BASE_Y + h - 5, z, darkPolished);
            set(level, ox + w - 8, BASE_Y + h - 5, z, darkPolished);

            // Pointed Gothic vault arch across nave
            for (int x = ox + 7; x <= ox + w - 7; x++) {
                int dist = Math.abs(x - cx);
                int ribY = BASE_Y + h - 1 - (dist * dist) / 28;
                set(level, x, Math.max(BASE_Y + 13, ribY), z, darkPolished);
            }

            // Delicate hanging chain chandelier on alternating bays
            if ((z - oz) % 12 == 6) {
                for (int y = BASE_Y + h - 2; y >= BASE_Y + 12; y--) {
                    set(level, cx, y, z, chain);
                }
                set(level, cx, BASE_Y + 11, z, Blocks.IRON_BARS.defaultBlockState());
                set(level, cx - 1, BASE_Y + 11, z, Blocks.IRON_BARS.defaultBlockState());
                set(level, cx + 1, BASE_Y + 11, z, Blocks.IRON_BARS.defaultBlockState());
                set(level, cx - 1, BASE_Y + 10, z, hangingLantern);
                set(level, cx + 1, BASE_Y + 10, z, hangingLantern);
            }
        }

        // Tall multi-color stained glass lancet windows on BOTH East and West clerestories!
        // At dayTime 9600..10600 (elevation 36->21 deg), sun blasts directly through West windows onto the quartz aisle!
        DyeColor[] palette = {
                DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW,
                DyeColor.CYAN, DyeColor.LIGHT_BLUE, DyeColor.MAGENTA
        };
        int windowIdx = 0;
        for (int z = oz + 8; z <= oz + l - 10; z += 6) {
            DyeColor color = palette[windowIdx % palette.length];
            BlockState stained = Blocks.STAINED_GLASS.pick(color).defaultBlockState();
            for (int wx : new int[]{ox, ox + w}) {
                fill(level, wx, BASE_Y + 4, z, wx, BASE_Y + 13, z + 2, stained);
                set(level, wx, BASE_Y + 14, z + 1, stained);
            }
            windowIdx++;
        }

        // Grand South Kaleidoscope Rose Window (15x15 diameter at z = oz + l)
        int cy = BASE_Y + 11;
        for (int dx = -7; dx <= 7; dx++) {
            for (int dy = -7; dy <= 7; dy++) {
                double r = Math.hypot(dx, dy);
                if (r <= 7.2) {
                    DyeColor ringColor;
                    if (r < 1.8) ringColor = DyeColor.YELLOW;
                    else if (r < 3.6) ringColor = ((dx + dy) & 1) == 0 ? DyeColor.ORANGE : DyeColor.RED;
                    else if (r < 5.4) ringColor = ((dx * dy) >= 0) ? DyeColor.CYAN : DyeColor.LIGHT_BLUE;
                    else ringColor = DyeColor.PURPLE;
                    set(level, cx + dx, cy + dy, oz + l, Blocks.STAINED_GLASS.pick(ringColor).defaultBlockState());
                }
            }
        }

        // Overhead glass oculi directly over optical sculptures so noon/afternoon shafts illuminate them from above
        fill(level, cx - 2, BASE_Y + h, oz + 16, cx + 2, BASE_Y + h, oz + 18, Blocks.GLASS.defaultBlockState());
        fill(level, cx - 2, BASE_Y + h, oz + 24, cx + 2, BASE_Y + h, oz + 26, Blocks.STAINED_GLASS.pick(DyeColor.CYAN).defaultBlockState());
        fill(level, cx - 2, BASE_Y + h, oz + 30, cx + 2, BASE_Y + h, oz + 34, Blocks.STAINED_GLASS.pick(DyeColor.LIGHT_BLUE).defaultBlockState());

        // Hero Optical Sculptures along the cathedral nave:
        // 1. Clear glass & glacial ice twin prism obelisks
        placePedestal(level, cx - 4, oz + 17, Blocks.GLASS.defaultBlockState(), 4);
        placePedestal(level, cx + 4, oz + 17, Blocks.ICE.defaultBlockState(), 4);
        // 2. Golden honey & emerald slime dielectric blocks
        placePedestal(level, cx - 4, oz + 25, Blocks.HONEY_BLOCK.defaultBlockState(), 3);
        placePedestal(level, cx + 4, oz + 25, Blocks.SLIME_BLOCK.defaultBlockState(), 3);
        // 3. Monumental floating faceted Sapphire Crystal Prism (minecraft:polished_diorite, custom pack IOR = 1.65!)
        //    suspended above a dark reflecting water basin right in front of the Rose Window!
        fill(level, cx - 3, BASE_Y, oz + 29, cx + 3, BASE_Y, oz + 35, blackstone);
        fill(level, cx - 2, BASE_Y, oz + 30, cx + 2, BASE_Y, oz + 34, Blocks.WATER.defaultBlockState());
        BlockState sapphire = Blocks.POLISHED_DIORITE.defaultBlockState();
        // Faceted octahedron-like 3x3x3 sapphire crystal floating at y = BASE_Y + 3..5
        set(level, cx, BASE_Y + 2, oz + 32, sapphire);
        fill(level, cx - 1, BASE_Y + 3, oz + 31, cx + 1, BASE_Y + 4, oz + 33, sapphire);
        set(level, cx, BASE_Y + 5, oz + 32, sapphire);

        // Stained-glass rainbow caustic prism screen standing in front of the sweeping dual torches (z = oz+21)
        for (int dx = -4; dx <= 4; dx++) {
            DyeColor col = switch (Math.floorMod(dx + 4, 4)) {
                case 0 -> DyeColor.RED;
                case 1 -> DyeColor.ORANGE;
                case 2 -> DyeColor.CYAN;
                default -> DyeColor.LIGHT_BLUE;
            };
            for (int dy = 1; dy <= 5; dy++) {
                set(level, cx + dx, BASE_Y + dy, oz + 21, Blocks.STAINED_GLASS.pick(col).defaultBlockState());
            }
        }
    }

    private static void placePedestal(ServerLevel level, int x, int z, BlockState medium, int height) {
        BlockState base = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        fill(level, x - 1, BASE_Y + 1, z - 1, x + 1, BASE_Y + 1, z + 1, base);
        for (int dy = 2; dy < 2 + height; dy++) {
            set(level, x, BASE_Y + dy, z, medium);
        }
    }

    // =========================================================================
    // THEATER 4A: Rain-Slicked Lantern Boulevard & Clocktower (x=96..136, z=112..172)
    // Used for: Shot 06 (Wet Surface Directional Specular + Orange-Teal Rain Fog)
    // =========================================================================
    private static void buildRainStreet(ServerLevel level) {
        int ox = STREET_X, oz = STREET_Z;
        BlockState road = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState puddleTile = Blocks.POLISHED_BLACKSTONE.defaultBlockState();
        BlockState cobble = Blocks.DEEPSLATE_TILES.defaultBlockState();
        BlockState curb = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState timber = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState chain = Blocks.IRON_CHAIN.defaultBlockState();

        // Rain-slicked boulevard with subtle dark puddle pools that maximize wet directional specular shimmer
        for (int x = ox + 10; x <= ox + 26; x++) {
            for (int z = oz; z <= oz + 58; z++) {
                boolean centerStrip = (x >= ox + 13 && x <= ox + 23);
                int h = hash(x, 1, z) % 7;
                BlockState s = !centerStrip ? curb : (h <= 2 ? road : (h <= 4 ? puddleTile : cobble));
                set(level, x, BASE_Y, z, s);
            }
        }

        // Layered medieval half-timber facades with warm amber windows & alternating warm/soul lanterns
        for (int z = oz + 4; z <= oz + 44; z += 10) {
            buildStreetFacade(level, ox + 1, z, 9, 8, 9 + (z % 3), timber, log, curb, true);
            buildStreetFacade(level, ox + 27, z, 9, 8, 10 + ((z + 1) % 3), timber, log, curb, false);

            boolean soul = (z - oz) % 20 == 14;
            BlockState lamp = (soul ? Blocks.SOUL_LANTERN : Blocks.LANTERN).defaultBlockState()
                    .setValue(LanternBlock.HANGING, true);
            for (int postX : new int[]{ox + 11, ox + 25}) {
                int arm = (postX == ox + 11) ? 1 : -1;
                for (int y = BASE_Y + 1; y <= BASE_Y + 5; y++) set(level, postX, y, z + 3, Blocks.SPRUCE_FENCE.defaultBlockState());
                set(level, postX + arm, BASE_Y + 5, z + 3, Blocks.SPRUCE_FENCE.defaultBlockState());
                set(level, postX + arm, BASE_Y + 4, z + 3, lamp);
            }
            // Overhead lantern festoon chain spanning street on alternate bays
            if ((z - oz) % 20 == 4) {
                for (int x = ox + 12; x <= ox + 24; x++) {
                    set(level, x, BASE_Y + 7, z + 6, chain);
                }
                set(level, ox + 18, BASE_Y + 6, z + 6, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true));
            }
        }

        // Street-end stone archway (z = oz+51..52)
        fill(level, ox + 10, BASE_Y + 1, oz + 51, ox + 26, BASE_Y + 11, oz + 52, curb);
        fill(level, ox + 14, BASE_Y + 1, oz + 51, ox + 22, BASE_Y + 7, oz + 52, Blocks.AIR.defaultBlockState());
        fill(level, ox + 15, BASE_Y + 8, oz + 51, ox + 21, BASE_Y + 8, oz + 52, Blocks.AIR.defaultBlockState());
        set(level, ox + 18, BASE_Y + 7, oz + 51, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true));

        // Monumental Gothic Clocktower rising in the misty rainy distance (z = oz+60..66)
        int tx = ox + 18, tz = oz + 63;
        fill(level, tx - 3, BASE_Y + 1, tz - 3, tx + 3, BASE_Y + 22, tz + 3, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fill(level, tx - 2, BASE_Y + 1, tz - 2, tx + 2, BASE_Y + 21, tz + 2, Blocks.AIR.defaultBlockState());
        // Glowing warm clock face facing down the rainy boulevard
        fill(level, tx - 1, BASE_Y + 16, tz - 3, tx + 1, BASE_Y + 18, tz - 3, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
        fill(level, tx - 2, BASE_Y + 23, tz - 2, tx + 2, BASE_Y + 26, tz + 2, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        fill(level, tx - 1, BASE_Y + 27, tz - 1, tx + 1, BASE_Y + 29, tz + 1, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        set(level, tx, BASE_Y + 30, tz, Blocks.SEA_LANTERN.defaultBlockState());
    }

    private static void buildStreetFacade(ServerLevel level, int x0, int z0, int w, int d, int h,
                                          BlockState wall, BlockState frame, BlockState stone, boolean faceEast) {
        fill(level, x0, BASE_Y + 1, z0, x0 + w - 1, BASE_Y + 3, z0 + d - 1, stone);
        fill(level, x0, BASE_Y + 4, z0, x0 + w - 1, BASE_Y + h, z0 + d - 1, wall);
        fill(level, x0 + 1, BASE_Y + 1, z0 + 1, x0 + w - 2, BASE_Y + h - 1, z0 + d - 2, Blocks.AIR.defaultBlockState());
        for (int y = BASE_Y + 1; y <= BASE_Y + h; y++) {
            set(level, x0, y, z0, frame);
            set(level, x0 + w - 1, y, z0, frame);
            set(level, x0, y, z0 + d - 1, frame);
            set(level, x0 + w - 1, y, z0 + d - 1, frame);
        }
        int frontX = faceEast ? x0 + w - 1 : x0;
        int interiorX = faceEast ? frontX - 1 : frontX + 1;
        for (int dz : new int[]{2, 5}) {
            fill(level, frontX, BASE_Y + 2, z0 + dz, frontX, BASE_Y + 3, z0 + dz + 1, Blocks.GLASS.defaultBlockState());
            set(level, interiorX, BASE_Y + 2, z0 + dz, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
            fill(level, frontX, BASE_Y + 6, z0 + dz, frontX, BASE_Y + 7, z0 + dz + 1,
                    Blocks.STAINED_GLASS.pick(DyeColor.ORANGE).defaultBlockState());
            set(level, interiorX, BASE_Y + 6, z0 + dz, Blocks.SHROOMLIGHT.defaultBlockState());
        }
        // Timber belt course & pitched deepslate roof overhang
        for (int z = z0; z <= z0 + d - 1; z++) set(level, frontX, BASE_Y + 4, z, frame);
        fill(level, x0 - 1, BASE_Y + h + 1, z0 - 1, x0 + w, BASE_Y + h + 1, z0 + d, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fill(level, x0 + 1, BASE_Y + h + 2, z0, x0 + w - 2, BASE_Y + h + 2, z0 + d - 1, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
    }

    // =========================================================================
    // THEATER 4B: Amethyst & Basalt Dynamic Light Grotto (x=148..184, z=112..154)
    // Used for: Shot 07 (Colored Dynamic Lights, Rolling Items, Beams, Mobs, Lightning)
    // =========================================================================
    private static void buildDynamicLightCavern(ServerLevel level) {
        int ox = CAVERN_X, oz = CAVERN_Z;
        int w = 36, l = 42, h = 17;
        BlockState dark = Blocks.SMOOTH_BASALT.defaultBlockState();
        BlockState floorStone = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState slate = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        BlockState amethyst = Blocks.AMETHYST_BLOCK.defaultBlockState();

        fill(level, ox, BASE_Y, oz, ox + w, BASE_Y + h, oz + l, dark);
        fill(level, ox + 1, BASE_Y + 1, oz + 1, ox + w - 1, BASE_Y + h - 1, oz + l - 1, Blocks.AIR.defaultBlockState());
        fill(level, ox + 1, BASE_Y, oz + 1, ox + w - 1, BASE_Y, oz + l - 1, floorStone);

        // Stepped blackstone amphitheater stairs for rolling luminous items (z = oz+10..14)
        for (int step = 0; step < 5; step++) {
            fill(level, ox + 12, BASE_Y + 1, oz + 10 + step, ox + 24, BASE_Y + 5 - step, oz + 10 + step, slate);
        }

        // Dramatic amethyst-inlaid shadow pillars + stalactites catching colored dynamic rays
        for (int z = oz + 14; z <= oz + 34; z += 5) {
            for (int y = BASE_Y + 1; y <= BASE_Y + h - 1; y++) {
                BlockState p = (y % 4 == 0) ? amethyst : slate;
                set(level, ox + 10, y, z, p);
                set(level, ox + 26, y, z, p);
            }
            // Amethyst ceiling crystal clusters
            fill(level, ox + 13, BASE_Y + h - 2, z, ox + 14, BASE_Y + h - 1, z, amethyst);
            fill(level, ox + 22, BASE_Y + h - 2, z, ox + 23, BASE_Y + h - 1, z, amethyst);
        }

        // Twin colored beacon bases (cyan & crimson) at back corners with narrow sky shafts
        buildColoredBeacon(level, ox + 12, oz + 34, DyeColor.CYAN, h);
        buildColoredBeacon(level, ox + 24, oz + 34, DyeColor.RED, h);

        // Open lightning oculus over center rear stage (x=ox+18, z=oz+32)
        fill(level, ox + 16, BASE_Y + h, oz + 30, ox + 20, BASE_Y + h, oz + 34, Blocks.AIR.defaultBlockState());

        // Ambient key-light rig: keeps the cavern readable from frame 0 so the colored dynamic
        // lights read as accents against a visible stage instead of an almost black frame.
        // Sea lanterns (cool cyan) under the amphitheater lip + warm froglights on the pillars.
        for (int x = ox + 13; x <= ox + 23; x += 2) {
            set(level, x, BASE_Y + 1, oz + 9, Blocks.SEA_LANTERN.defaultBlockState());
        }
        for (int z = oz + 14; z <= oz + 34; z += 5) {
            set(level, ox + 11, BASE_Y + 6, z, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
            set(level, ox + 25, BASE_Y + 6, z, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
        }
        // Amethyst + glowstone accents along the near floor edge facing the camera rail
        for (int x = ox + 12; x <= ox + 24; x += 3) {
            set(level, x, BASE_Y + 1, oz + 6, Blocks.AMETHYST_BLOCK.defaultBlockState());
            set(level, x, BASE_Y + 1, oz + 5, Blocks.GLOWSTONE.defaultBlockState());
        }
        // Low-power ceiling wash so the stalactites silhouette against a lit vault
        for (int x = ox + 10; x <= ox + 26; x += 4) {
            set(level, x, BASE_Y + h - 1, oz + 12, Blocks.GLOWSTONE.defaultBlockState());
            set(level, x, BASE_Y + h - 1, oz + 24, Blocks.GLOWSTONE.defaultBlockState());
        }
    }

    private static void buildColoredBeacon(ServerLevel level, int bx, int bz, DyeColor dye, int roofH) {
        fill(level, bx - 1, BASE_Y, bz - 1, bx + 1, BASE_Y, bz + 1, Blocks.IRON_BLOCK.defaultBlockState());
        set(level, bx, BASE_Y + 1, bz, Blocks.BEACON.defaultBlockState());
        set(level, bx, BASE_Y + 2, bz, Blocks.STAINED_GLASS.pick(dye).defaultBlockState());
        set(level, bx, BASE_Y + roofH, bz, Blocks.AIR.defaultBlockState());
    }

    // =========================================================================
    // THEATER 4C: Golden-Hour Roman Aqueduct & Hilltop Citadel (x=96..204, z=188..248)
    // Used for: Shot 08 (DLSS 2x Flight with StatusHud -> Live Gaussian-Blur Experimental Card)
    // =========================================================================
    private static void buildScenicOverlook(ServerLevel level) {
        int ox = VISTA_X, oz = VISTA_Z;
        BlockState quartz = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState slate = Blocks.DEEPSLATE_BRICKS.defaultBlockState();

        // True semicircular arched Roman Aqueduct spanning x = ox+4..ox+96 at z = oz+24
        for (int x = ox + 4; x <= ox + 96; x++) {
            int lx = x - ox;
            int bayOffset = Math.floorMod(lx, 12);
            int distFromCenter = Math.abs(bayOffset - 6);
            // Pier at bayOffset == 0,1,11; semicircular stone arch opening from y = BASE_Y+1..11
            int archClearTop = (distFromCenter <= 4)
                    ? (BASE_Y + 7 + (int) Math.round(Math.sqrt(Math.max(0.0, 20.0 - distFromCenter * distFromCenter))))
                    : BASE_Y;
            for (int y = BASE_Y + 1; y <= BASE_Y + 13; y++) {
                if (distFromCenter <= 4 && y <= archClearTop) continue;
                BlockState masonry = weatheredStone(x + y * 3);
                fill(level, x, y, oz + 23, x, y, oz + 25, masonry);
            }
            // Top aqueduct water channel catching golden sunset specular highlights
            fill(level, x, BASE_Y + 12, oz + 23, x, BASE_Y + 13, oz + 25, weatheredStone(x));
            set(level, x, BASE_Y + 13, oz + 24, Blocks.WATER.defaultBlockState());
            set(level, x, BASE_Y + 14, oz + 23, slate);
            set(level, x, BASE_Y + 14, oz + 25, slate);
            if (bayOffset == 6) {
                set(level, x, BASE_Y + 15, oz + 23, Blocks.LANTERN.defaultBlockState());
                set(level, x, BASE_Y + 15, oz + 25, Blocks.LANTERN.defaultBlockState());
            }
        }

        // Twin landmark watchtowers framing the flight corridor
        buildWatchtower(level, ox + 24, oz + 12, 20, quartz, slate, BASE_Y);
        buildWatchtower(level, ox + 72, oz + 36, 23, quartz, slate, BASE_Y);

        // Tiered Golden-Hour Citadel crowning the far right horizon (x = ox+92..110, z = oz+44..60)
        int cx = ox + 100, cz = oz + 52;
        fill(level, cx - 8, BASE_Y + 1, cz - 8, cx + 8, BASE_Y + 10, cz + 8, Blocks.STONE_BRICKS.defaultBlockState());
        fill(level, cx - 6, BASE_Y + 11, cz - 6, cx + 6, BASE_Y + 18, cz + 6, quartz);
        fill(level, cx - 3, BASE_Y + 19, cz - 3, cx + 3, BASE_Y + 26, cz + 3, slate);
        set(level, cx, BASE_Y + 27, cz, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
        for (int dx : new int[]{-8, 8}) {
            for (int dz : new int[]{-8, 8}) {
                fill(level, cx + dx - 1, BASE_Y + 1, cz + dz - 1, cx + dx + 1, BASE_Y + 16, cz + dz + 1, slate);
                set(level, cx + dx, BASE_Y + 17, cz + dz, Blocks.LANTERN.defaultBlockState());
            }
        }

        // Lush mixed oak, spruce, and cherry forest parklands beneath the flight path
        for (int x = ox + 6; x <= ox + 92; x += 9) {
            for (int z = oz + 4; z <= oz + 46; z += 11) {
                if (Math.abs(z - (oz + 24)) < 5) continue;
                if (Math.hypot(x - (ox + 24), z - (oz + 12)) < 9) continue;
                if (Math.hypot(x - (ox + 72), z - (oz + 36)) < 9) continue;
                TreeKind kind = switch (Math.floorMod(x + z, 3)) {
                    case 0 -> TreeKind.SPRUCE;
                    case 1 -> TreeKind.CHERRY;
                    default -> TreeKind.OAK;
                };
                buildSculptedTree(level, x, BASE_Y + 1, z, 6 + ((x + z) & 3), kind);
            }
        }
    }

    private static void buildWatchtower(ServerLevel level, int cx, int cz, int h, BlockState trim, BlockState roof, int baseY) {
        for (int x = cx - 4; x <= cx + 4; x++) {
            for (int z = cz - 4; z <= cz + 4; z++) {
                boolean shell = (x == cx - 4 || x == cx + 4 || z == cz - 4 || z == cz + 4);
                if (!shell) continue;
                for (int y = baseY + 1; y <= baseY + h; y++) {
                    set(level, x, y, z, weatheredStone(x + y + z));
                }
            }
        }
        for (int y = baseY + 4; y <= baseY + h - 4; y += 5) {
            set(level, cx, y, cz - 4, Blocks.GLASS.defaultBlockState());
            set(level, cx, y, cz + 4, Blocks.GLASS.defaultBlockState());
            set(level, cx - 4, y, cz, Blocks.GLASS.defaultBlockState());
            set(level, cx + 4, y, cz, Blocks.GLASS.defaultBlockState());
            set(level, cx, y, cz, Blocks.OCHRE_FROGLIGHT.defaultBlockState());
        }
        fill(level, cx - 5, baseY + h + 1, cz - 5, cx + 5, baseY + h + 1, cz + 5, trim);
        fill(level, cx - 3, baseY + h + 2, cz - 3, cx + 3, baseY + h + 4, cz + 3, roof);
        set(level, cx, baseY + h + 5, cz, Blocks.SEA_LANTERN.defaultBlockState());
    }

    private enum TreeKind { OAK, SPRUCE, CHERRY }

    private static void buildSculptedTree(ServerLevel level, int x, int y0, int z, int height, TreeKind kind) {
        BlockState log = switch (kind) {
            case SPRUCE -> Blocks.SPRUCE_LOG.defaultBlockState();
            case CHERRY -> Blocks.CHERRY_LOG.defaultBlockState();
            case OAK -> Blocks.OAK_LOG.defaultBlockState();
        };
        BlockState leaves = (switch (kind) {
            case SPRUCE -> Blocks.SPRUCE_LEAVES;
            case CHERRY -> Blocks.CHERRY_LEAVES;
            case OAK -> Blocks.OAK_LEAVES;
        }).defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);

        for (int dy = 0; dy < height; dy++) set(level, x, y0 + dy, z, log);
        if (kind == TreeKind.SPRUCE) {
            for (int dy = 2; dy <= height + 2; dy++) {
                int r = Math.max(0, (height + 3 - dy) / 2);
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.abs(dx) + Math.abs(dz) <= r + 1 && (dx != 0 || dz != 0 || dy >= height)) {
                            set(level, x + dx, y0 + dy, z + dz, leaves);
                        }
                    }
                }
            }
        } else {
            int crownBase = y0 + height - 3;
            for (int dy = 0; dy <= 4; dy++) {
                int r = (dy == 0 || dy == 3) ? 2 : (dy == 4 ? 1 : 3);
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dz * dz <= r * r + 1) {
                            if (dx == 0 && dz == 0 && crownBase + dy < y0 + height) continue;
                            set(level, x + dx, crownBase + dy, z + dz, leaves);
                        }
                    }
                }
            }
        }
    }

    private static BlockState weatheredStone(int seed) {
        return switch (Math.floorMod(seed * 2654435761L, 7)) {
            case 0 -> Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
            case 1 -> Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
            default -> Blocks.STONE_BRICKS.defaultBlockState();
        };
    }

    private static int hash(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 2147483647;
        h = (h ^ (h >>> 13)) * 1274126177;
        return Math.abs(h ^ (h >>> 16));
    }

    /**
     * Generates the optional companion optical resource pack demonstrating custom-block IOR & absorption
     * (turns minecraft:polished_diorite in the Cathedral gallery into a sapphire crystal prism).
     */
    public static Path installCompanionOpticalPack(Path resourcePacksDir) throws IOException {
        Files.createDirectories(resourcePacksDir);
        Path zipPath = resourcePacksDir.resolve("mcvulkanrt-trailer-optics.zip");
        var packVersion = SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES);
        String mcmeta = JSON.toJson(Map.of("pack", Map.of(
                "description", "MCVulkanRT Trailer Companion Optics (Sapphire Crystal Prism)",
                "min_format", List.of(packVersion.major(), packVersion.minor()),
                "max_format", List.of(packVersion.major(), packVersion.minor())
        )));
        String crystalProfile = JSON.toJson(Map.of(
                "geometry", "full_cube",
                "index_of_refraction", 1.65,
                "absorption", List.of(0.24, 0.09, 0.03)
        ));
        try (var zip = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            zip.putNextEntry(new ZipEntry("pack.mcmeta"));
            zip.write(mcmeta.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("assets/minecraft/mcvulkanrt/optical_blocks/polished_diorite.json"));
            zip.write(crystalProfile.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        MCVulkanRTClient.LOG.info("TRAILER_OPTICAL_PACK_CREATED: {}", zipPath);
        return zipPath;
    }

    /** Copy the finished studio world save so it can be opened directly in a normal Minecraft client. */
    public static void exportWorldSave(Path sourceSaveDir, Path exportTargetDir) throws IOException {
        if (Files.exists(exportTargetDir)) {
            try (var walk = Files.walk(exportTargetDir)) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        Files.createDirectories(exportTargetDir);
        try (var walk = Files.walk(sourceSaveDir)) {
            for (Path src : walk.toList()) {
                Path rel = sourceSaveDir.relativize(src);
                String name = rel.getFileName() == null ? "" : rel.getFileName().toString();
                if (name.equals("session.lock")) continue;
                Path dst = exportTargetDir.resolve(rel);
                if (Files.isDirectory(src)) Files.createDirectories(dst);
                else Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        MCVulkanRTClient.LOG.info("TRAILER_WORLD_EXPORTED: {}", exportTargetDir);
    }

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
        int minX = Math.min(x0, x1), maxX = Math.max(x0, x1);
        int minY = Math.min(y0, y1), maxY = Math.max(y0, y1);
        int minZ = Math.min(z0, z1), maxZ = Math.max(z0, z1);
        var pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    level.setBlock(pos, state, PLACE_FLAGS);
                }
            }
        }
    }

    private static void set(ServerLevel level, int x, int y, int z, BlockState state) {
        level.setBlock(new BlockPos(x, y, z), state, PLACE_FLAGS);
    }
}
