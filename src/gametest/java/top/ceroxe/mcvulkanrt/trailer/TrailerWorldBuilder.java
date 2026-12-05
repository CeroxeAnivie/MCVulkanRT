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
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/**
 * Constructs the 4-theater MCVulkanRT Trailer Studio world on a deterministic flat-plus-ridge canvas.
 * Completely isolated inside src/gametest so production mod artifacts remain untouched.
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

    /** Build all four architectural theaters and surrounding horizon ridges in the overworld. */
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
        buildColonnadeCourtyard(level);
        buildOpticalLagoon(level);
        buildChiaroscuroCathedral(level);
        buildRainStreet(level);
        buildDynamicLightCavern(level);
        buildScenicOverlook(level);

        MCVulkanRTClient.LOG.info("TRAILER_WORLD_BUILT: elapsedMs={}, theaters=4+cavern+vista",
                (System.nanoTime() - started) / 1_000_000L);
    }

    /** Create a clean grassy horizon & subtle distant stone/spruce silhouettes to eliminate flat void feel. */
    private static void prepareFoundation(ServerLevel level) {
        fill(level, -24, BASE_Y - 10, -24, 212, BASE_Y - 1, 276, Blocks.STONE.defaultBlockState());
        fill(level, -24, BASE_Y, -24, 212, BASE_Y, 276, Blocks.GRASS_BLOCK.defaultBlockState());
        fill(level, -24, BASE_Y + 1, -24, 212, BASE_Y + 26, 276, Blocks.AIR.defaultBlockState());

        // Distant mountain silhouette behind Courtyard & Lagoon (z = 56..86)
        buildRidgeRange(level, -18, 170, 62, 84, 18, 13);
        // Distant mountain silhouette along far south vista (z = 248..272)
        buildRidgeRange(level, 68, 206, 248, 272, 24, 29);
    }

    private static void buildRidgeRange(ServerLevel level, int x0, int x1, int z0, int z1, int maxH, int seed) {
        int zMid = (z0 + z1) / 2;
        double zSpan = Math.max(1.0, (z1 - z0) * 0.5);
        for (int x = x0; x <= x1; x++) {
            double wave = 0.55
                    + 0.30 * Math.sin((x + seed) * 0.085)
                    + 0.15 * Math.cos((x - seed * 2) * 0.19);
            for (int z = z0; z <= z1; z++) {
                double zNorm = 1.0 - Math.abs(z - zMid) / zSpan;
                if (zNorm <= 0.0) continue;
                int h = (int) Math.round(maxH * wave * zNorm * zNorm);
                if (h <= 0) continue;
                for (int dy = 1; dy <= h; dy++) {
                    BlockState state = (dy == h && h < maxH * 0.68)
                            ? Blocks.GRASS_BLOCK.defaultBlockState()
                            : (dy >= h - 1 && h >= maxH * 0.72)
                            ? Blocks.STONE.defaultBlockState()
                            : Blocks.COBBLESTONE.defaultBlockState();
                    set(level, x, BASE_Y + dy, z, state);
                }
                // Scatter silhouettes of pine/oak trees along lower ridge slopes
                if (h >= 3 && h <= maxH * 0.55 && ((x * 31 + z * 17 + seed) & 31) == 0) {
                    buildSculptedTree(level, x, BASE_Y + h + 1, z, 5 + ((x + z) & 3), true);
                }
            }
        }
    }

    // =========================================================================
    // THEATER 1: Colonnade Courtyard & Sun-Penumbra Grove (x=0..44, z=0..44)
    // Used for: Main Title, RenderOptionsScreen RT off->on toggle, 10s Sun Timelapse
    // =========================================================================
    private static void buildColonnadeCourtyard(ServerLevel level) {
        int ox = COURTYARD_X, oz = COURTYARD_Z;
        BlockState quartz = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState pillar = Blocks.QUARTZ_PILLAR.defaultBlockState();
        BlockState slate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState bricks = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState lantern = Blocks.LANTERN.defaultBlockState();

        // Architectural courtyard paving with geometric light-catching quartz + deepslate strips
        for (int x = ox; x <= ox + 40; x++) {
            for (int z = oz; z <= oz + 40; z++) {
                int lx = x - ox, lz = z - oz;
                boolean border = lx <= 1 || lx >= 39 || lz <= 1 || lz >= 39;
                boolean gridLine = (lx % 6 == 0) || (lz % 6 == 0);
                BlockState floor = border ? bricks : (gridLine ? slate : quartz);
                set(level, x, BASE_Y, z, floor);
            }
        }

        // Shallow central reflecting water mirror (8x20) framed by polished deepslate curb
        fill(level, ox + 16, BASE_Y - 2, oz + 10, ox + 24, BASE_Y - 2, oz + 30, slate);
        fill(level, ox + 17, BASE_Y - 1, oz + 11, ox + 23, BASE_Y - 1, oz + 29, Blocks.PRISMARINE_BRICKS.defaultBlockState());
        fill(level, ox + 17, BASE_Y, oz + 11, ox + 23, BASE_Y, oz + 29, Blocks.WATER.defaultBlockState());
        for (int z = oz + 10; z <= oz + 30; z++) {
            set(level, ox + 16, BASE_Y, z, slate);
            set(level, ox + 24, BASE_Y, z, slate);
        }
        for (int x = ox + 16; x <= ox + 24; x++) {
            set(level, x, BASE_Y, oz + 10, slate);
            set(level, x, BASE_Y, oz + 30, slate);
        }

        // Twin tall colonnades along west (x=8) & east (x=32) casting crisp sun-penumbra beams
        for (int sideX : new int[]{ox + 8, ox + 32}) {
            for (int z = oz + 6; z <= oz + 34; z += 4) {
                set(level, sideX, BASE_Y + 1, z, slate);
                for (int y = BASE_Y + 2; y <= BASE_Y + 10; y++) {
                    set(level, sideX, y, z, pillar);
                }
                set(level, sideX, BASE_Y + 11, z, slate);
                // Subtle warm accent lantern on alternating inner bases
                int inward = (sideX == ox + 8) ? 1 : -1;
                if ((z - oz) % 8 == 6) {
                    set(level, sideX + inward, BASE_Y + 1, z, slate);
                    set(level, sideX + inward, BASE_Y + 2, z, lantern);
                }
            }
            // Top entablature beam
            fill(level, sideX, BASE_Y + 11, oz + 6, sideX, BASE_Y + 11, oz + 34, slate);
            fill(level, sideX, BASE_Y + 12, oz + 6, sideX, BASE_Y + 12, oz + 34, quartz);
        }

        // Overhead rhythmic pergola ribs spanning colonnade -> dramatic moving shadow bars during sun timelapse!
        for (int z = oz + 8; z <= oz + 32; z += 3) {
            fill(level, ox + 8, BASE_Y + 12, z, ox + 15, BASE_Y + 12, z, stoneBricks);
            fill(level, ox + 25, BASE_Y + 12, z, ox + 32, BASE_Y + 12, z, stoneBricks);
            if ((z - oz) % 6 == 2) {
                // Full-span triumphal arch rib over the reflecting pool
                fill(level, ox + 15, BASE_Y + 13, z, ox + 25, BASE_Y + 13, z, quartz);
            }
        }

        // Rear monumental framed portal wall at z=38 with three open sunlit archways
        fill(level, ox + 4, BASE_Y + 1, oz + 38, ox + 36, BASE_Y + 13, oz + 39, bricks);
        for (int archX : new int[]{ox + 10, ox + 20, ox + 30}) {
            fill(level, archX - 2, BASE_Y + 1, oz + 38, archX + 2, BASE_Y + 8, oz + 39, Blocks.AIR.defaultBlockState());
            fill(level, archX - 1, BASE_Y + 9, oz + 38, archX + 1, BASE_Y + 10, oz + 39, Blocks.AIR.defaultBlockState());
        }

        // Hand-sculpted leafy oak trees flanking the courtyard for organic cutout leaf shadows
        buildSculptedTree(level, ox + 3, BASE_Y + 1, oz + 12, 7, false);
        buildSculptedTree(level, ox + 37, BASE_Y + 1, oz + 14, 8, false);
        buildSculptedTree(level, ox + 4, BASE_Y + 1, oz + 28, 8, false);
        buildSculptedTree(level, ox + 36, BASE_Y + 1, oz + 30, 7, false);
        buildSculptedTree(level, ox + 12, BASE_Y + 1, oz + 45, 9, false);
        buildSculptedTree(level, ox + 28, BASE_Y + 1, oz + 46, 8, false);
    }

    // =========================================================================
    // THEATER 2: Terraced Optical Lagoon & Sloped Cascade (x=96..156, z=0..56)
    // Used for: High-Key Water Optics, Refraction, Beer-Lambert Absorption, Underwater Dive
    // =========================================================================
    private static void buildOpticalLagoon(ServerLevel level) {
        int ox = LAGOON_X, oz = LAGOON_Z;
        BlockState sand = Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        BlockState cutSand = Blocks.CUT_SANDSTONE.defaultBlockState();
        BlockState prismarine = Blocks.PRISMARINE_BRICKS.defaultBlockState();
        BlockState darkPris = Blocks.DARK_PRISMARINE.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState seaLantern = Blocks.SEA_LANTERN.defaultBlockState();

        // Carve stepped optical lagoon: shallow shelf (depth 1-2) -> mid terrace (depth 4) -> deep pool (depth 8)
        for (int x = ox + 2; x <= ox + 48; x++) {
            for (int z = oz + 4; z <= oz + 44; z++) {
                int lx = x - ox, lz = z - oz;
                // Natural elliptical coastal silhouette
                double nx = (lx - 25.0) / 22.0;
                double nz = (lz - 24.0) / 19.0;
                double r2 = nx * nx + nz * nz;
                if (r2 > 1.0) continue;

                int depth;
                if (lx < 16) depth = 2;
                else if (lx < 26) depth = 4;
                else if (lx < 36) depth = 6;
                else depth = 8;
                // Smooth radial shoaling near shoreline
                int edgeDepth = Math.max(1, (int) Math.round((1.0 - Math.sqrt(r2)) * 9.0));
                depth = Math.min(depth, edgeDepth);

                int floorY = BASE_Y - depth;
                // High-contrast underwater checkerboard/mosaic pattern so refraction & caustics pop!
                boolean checker = ((x >> 1) + (z >> 1)) % 2 == 0;
                BlockState floor = (depth <= 2)
                        ? (checker ? sand : cutSand)
                        : (depth <= 5 ? (checker ? sand : prismarine) : (checker ? prismarine : darkPris));
                set(level, x, floorY - 1, z, Blocks.STONE.defaultBlockState());
                set(level, x, floorY, z, floor);
                for (int y = floorY + 1; y <= BASE_Y; y++) {
                    set(level, x, y, z, water);
                }
                // Subtle sunken sea lanterns in deep zone for luminous underwater depth cues
                if (depth >= 6 && lx % 8 == 0 && lz % 8 == 0) {
                    set(level, x, floorY, z, seaLantern);
                }
            }
        }

        // Sandy sunlit boardwalk / beach lip around west shore + waterlogged stair/slab edge
        for (int z = oz + 12; z <= oz + 36; z++) {
            set(level, ox + 5, BASE_Y, z, sand);
            set(level, ox + 6, BASE_Y, z, Blocks.SMOOTH_SANDSTONE_SLAB.defaultBlockState()
                    .setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                    .setValue(SlabBlock.WATERLOGGED, true));
        }

        // Graceful arched stone footbridge spanning the lagoon at x = ox+22..25
        for (int z = oz + 4; z <= oz + 44; z++) {
            double t = (z - (oz + 24.0)) / 18.0;
            int archY = BASE_Y + 1 + (int) Math.round(Math.max(0.0, 1.0 - t * t) * 4.5);
            for (int bx = ox + 22; bx <= ox + 25; bx++) {
                set(level, bx, archY, z, cutSand);
                if (bx == ox + 22 || bx == ox + 25) {
                    if (z % 4 == 0) {
                        set(level, bx, archY + 1, z, Blocks.SANDSTONE_WALL.defaultBlockState());
                        if (z % 8 == 0) set(level, bx, archY + 2, z, Blocks.LANTERN.defaultBlockState());
                    }
                }
            }
        }

        // Elevated rock bluff on east shore (x=ox+44..54) with a sloped flowing water cascade!
        fill(level, ox + 44, BASE_Y + 1, oz + 14, ox + 54, BASE_Y + 9, oz + 34, Blocks.STONE.defaultBlockState());
        fill(level, ox + 44, BASE_Y + 10, oz + 14, ox + 54, BASE_Y + 10, oz + 34, Blocks.GRASS_BLOCK.defaultBlockState());
        // Carve waterfall channel descending in terraced slopes into the lagoon
        fill(level, ox + 43, BASE_Y + 7, oz + 21, ox + 48, BASE_Y + 10, oz + 27, Blocks.AIR.defaultBlockState());
        fill(level, ox + 43, BASE_Y + 6, oz + 22, ox + 47, BASE_Y + 6, oz + 26, Blocks.STONE_BRICKS.defaultBlockState());
        fill(level, ox + 45, BASE_Y + 7, oz + 22, ox + 47, BASE_Y + 7, oz + 26, water);
        // Sloped flowing water lip & cascade sheet
        for (int z = oz + 22; z <= oz + 26; z++) {
            set(level, ox + 44, BASE_Y + 7, z, water.setValue(LiquidBlock.LEVEL, 2));
            set(level, ox + 43, BASE_Y + 7, z, water.setValue(LiquidBlock.LEVEL, 4));
            for (int y = BASE_Y + 1; y <= BASE_Y + 6; y++) {
                set(level, ox + 43, y, z, water.setValue(LiquidBlock.LEVEL, 8));
            }
        }
        // Tropical-style coastal trees framing the cliff
        buildSculptedTree(level, ox + 49, BASE_Y + 11, oz + 17, 6, false);
        buildSculptedTree(level, ox + 50, BASE_Y + 11, oz + 31, 7, false);
        buildSculptedTree(level, ox + 4, BASE_Y + 1, oz + 8, 6, false);
    }

    // =========================================================================
    // THEATER 3: Chiaroscuro Cathedral of Optics (x=0..34, z=112..156)
    // Used for: Dark-to-Bright Optical Media, Stained Glass Caustics, Ice/Honey/Custom Crystal
    // =========================================================================
    private static void buildChiaroscuroCathedral(ServerLevel level) {
        int ox = CATHEDRAL_X, oz = CATHEDRAL_Z;
        int w = 34, l = 44, h = 19;
        BlockState darkBrick = Blocks.DEEPSLATE_BRICKS.defaultBlockState();
        BlockState darkPolished = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState blackstone = Blocks.POLISHED_BLACKSTONE.defaultBlockState();
        BlockState lightAisle = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        // Solid dark outer shell (zero stray sky leaks -> deep Caravaggio shadow floor)
        fill(level, ox, BASE_Y, oz, ox + w, BASE_Y + h, oz + l, darkBrick);
        fill(level, ox + 1, BASE_Y + 1, oz + 1, ox + w - 1, BASE_Y + h - 1, oz + l - 1, air);

        // Dark polished floor with pale central caustic-receiving aisle (x = ox+11..ox+23)
        for (int x = ox + 1; x <= ox + w - 1; x++) {
            for (int z = oz + 1; z <= oz + l - 1; z++) {
                boolean aisle = (x >= ox + 11 && x <= ox + 23 && z >= oz + 6 && z <= oz + l - 6);
                boolean strip = aisle && ((x == ox + 11 || x == ox + 23) || (z % 6 == 0));
                set(level, x, BASE_Y, z, aisle ? (strip ? blackstone : lightAisle) : darkPolished);
            }
        }

        // Ribbed gothic nave columns & ceiling vault arches every 6 blocks
        for (int z = oz + 6; z <= oz + l - 6; z += 6) {
            for (int y = BASE_Y + 1; y <= BASE_Y + h - 2; y++) {
                set(level, ox + 7, y, z, blackstone);
                set(level, ox + w - 7, y, z, blackstone);
            }
            // Vaulted ceiling rib
            for (int x = ox + 7; x <= ox + w - 7; x++) {
                int dist = Math.abs(x - (ox + w / 2));
                int ribY = BASE_Y + h - 1 - (dist * dist) / 36;
                set(level, x, Math.max(BASE_Y + 12, ribY), z, darkPolished);
            }
        }

        // Tall multi-color stained glass lancet windows along BOTH East and West clerestories!
        DyeColor[] palette = {
                DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW,
                DyeColor.CYAN, DyeColor.LIGHT_BLUE, DyeColor.MAGENTA
        };
        int windowIdx = 0;
        for (int z = oz + 8; z <= oz + l - 10; z += 6) {
            DyeColor color = palette[windowIdx % palette.length];
            BlockState stained = Blocks.STAINED_GLASS.pick(color).defaultBlockState();
            for (int wx : new int[]{ox, ox + w}) {
                // Lancet window 3 wide × 9 tall
                fill(level, wx, BASE_Y + 4, z, wx, BASE_Y + 12, z + 2, stained);
                set(level, wx, BASE_Y + 13, z + 1, stained);
            }
            windowIdx++;
        }

        // Grand South Rose Window (z = oz + l) — iconic kaleidoscope backdrop!
        int cx = ox + w / 2, cy = BASE_Y + 10;
        for (int dx = -6; dx <= 6; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                double r = Math.hypot(dx, dy);
                if (r <= 6.2) {
                    DyeColor ringColor;
                    if (r < 1.8) ringColor = DyeColor.YELLOW;
                    else if (r < 3.4) ringColor = ((dx + dy) & 1) == 0 ? DyeColor.ORANGE : DyeColor.RED;
                    else if (r < 4.9) ringColor = ((dx * dy) >= 0) ? DyeColor.CYAN : DyeColor.LIGHT_BLUE;
                    else ringColor = DyeColor.PURPLE;
                    set(level, cx + dx, cy + dy, oz + l, Blocks.STAINED_GLASS.pick(ringColor).defaultBlockState());
                }
            }
        }

        // Narrow ceiling skylight oculus slots filled with clear/dyed glass directly over optical pedestals
        fill(level, cx - 2, BASE_Y + h, oz + 16, cx + 2, BASE_Y + h, oz + 18, Blocks.GLASS.defaultBlockState());
        fill(level, cx - 2, BASE_Y + h, oz + 24, cx + 2, BASE_Y + h, oz + 26, Blocks.STAINED_GLASS.pick(DyeColor.CYAN).defaultBlockState());
        fill(level, cx - 2, BASE_Y + h, oz + 32, cx + 2, BASE_Y + h, oz + 34, Blocks.STAINED_GLASS.pick(DyeColor.ORANGE).defaultBlockState());

        // Central Optical Media Pedestal Gallery along the nave (Clear Glass, Ice, Honey, Slime, Custom Crystal)
        placePedestal(level, cx - 4, oz + 17, Blocks.GLASS.defaultBlockState(), 3);
        placePedestal(level, cx + 4, oz + 17, Blocks.ICE.defaultBlockState(), 3);
        placePedestal(level, cx - 4, oz + 25, Blocks.HONEY_BLOCK.defaultBlockState(), 2);
        placePedestal(level, cx + 4, oz + 25, Blocks.SLIME_BLOCK.defaultBlockState(), 2);
        // Custom optical resource-pack crystal monolith (minecraft:polished_diorite)
        placePedestal(level, cx, oz + 31, Blocks.POLISHED_DIORITE.defaultBlockState(), 3);

        // Stained-glass caustic screen standing right in front of the moving torch rail (z = oz+21)
        for (int dx = -4; dx <= 4; dx++) {
            DyeColor col = switch (Math.floorMod(dx + 4, 4)) {
                case 0 -> DyeColor.RED;
                case 1 -> DyeColor.ORANGE;
                case 2 -> DyeColor.CYAN;
                default -> DyeColor.LIGHT_BLUE;
            };
            for (int dy = 1; dy <= 4; dy++) {
                set(level, cx + dx, BASE_Y + dy, oz + 21, Blocks.STAINED_GLASS.pick(col).defaultBlockState());
            }
        }
    }

    private static void placePedestal(ServerLevel level, int x, int z, BlockState medium, int height) {
        BlockState base = Blocks.POLISHED_BLACKSTONE.defaultBlockState();
        fill(level, x - 1, BASE_Y + 1, z - 1, x + 1, BASE_Y + 1, z + 1, base);
        for (int dy = 2; dy < 2 + height; dy++) {
            set(level, x, BASE_Y + dy, z, medium);
        }
    }

    // =========================================================================
    // THEATER 4A: Rain-Slicked Lantern Street (x=96..136, z=112..166)
    // Used for: Cold Rain Specular Reflections, Warm Lantern vs Cool Fog Contrast
    // =========================================================================
    private static void buildRainStreet(ServerLevel level) {
        int ox = STREET_X, oz = STREET_Z;
        BlockState road = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState cobble = Blocks.DEEPSLATE_TILES.defaultBlockState();
        BlockState curb = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState timber = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState log = Blocks.DARK_OAK_LOG.defaultBlockState();
        BlockState roof = Blocks.DEEPSLATE_TILE_STAIRS.defaultBlockState();

        // Wet-reflective central boulevard (x = ox+10..ox+26, z = oz..oz+52)
        for (int x = ox + 10; x <= ox + 26; x++) {
            for (int z = oz; z <= oz + 52; z++) {
                boolean centerStrip = (x >= ox + 13 && x <= ox + 23);
                boolean puddlePattern = ((x * 7 + z * 11) % 5 != 0);
                set(level, x, BASE_Y, z, centerStrip ? (puddlePattern ? road : cobble) : curb);
            }
        }

        // Two rows of atmospheric medieval facades with warm lanterns & soul lanterns
        for (int z = oz + 4; z <= oz + 44; z += 10) {
            buildStreetFacade(level, ox + 1, z, 9, 8, 9 + (z % 3), timber, log, curb, true);
            buildStreetFacade(level, ox + 27, z, 9, 8, 10 + ((z + 1) % 3), timber, log, curb, false);

            // Overhanging lamp posts projecting pools of warm light onto the rain-slicked road
            boolean soul = (z - oz) % 20 == 14;
            BlockState lamp = soul ? Blocks.SOUL_LANTERN.defaultBlockState() : Blocks.LANTERN.defaultBlockState();
            for (int postX : new int[]{ox + 11, ox + 25}) {
                int arm = (postX == ox + 11) ? 1 : -1;
                for (int y = BASE_Y + 1; y <= BASE_Y + 5; y++) set(level, postX, y, z + 3, Blocks.SPRUCE_FENCE.defaultBlockState());
                set(level, postX + arm, BASE_Y + 5, z + 3, Blocks.SPRUCE_FENCE.defaultBlockState());
                set(level, postX + arm, BASE_Y + 4, z + 3, lamp);
            }
        }
        // Subtle street-end stone archway framing the atmospheric rainy distance
        fill(level, ox + 10, BASE_Y + 1, oz + 51, ox + 26, BASE_Y + 10, oz + 52, curb);
        fill(level, ox + 14, BASE_Y + 1, oz + 51, ox + 22, BASE_Y + 7, oz + 52, Blocks.AIR.defaultBlockState());
        set(level, ox + 18, BASE_Y + 7, oz + 51, Blocks.LANTERN.defaultBlockState());
    }

    private static void buildStreetFacade(ServerLevel level, int x0, int z0, int w, int d, int h,
                                          BlockState wall, BlockState frame, BlockState stone, boolean faceEast) {
        fill(level, x0, BASE_Y + 1, z0, x0 + w - 1, BASE_Y + 3, z0 + d - 1, stone);
        fill(level, x0, BASE_Y + 4, z0, x0 + w - 1, BASE_Y + h, z0 + d - 1, wall);
        fill(level, x0 + 1, BASE_Y + 1, z0 + 1, x0 + w - 2, BASE_Y + h - 1, z0 + d - 2, Blocks.AIR.defaultBlockState());
        // Corner timber beams
        for (int y = BASE_Y + 1; y <= BASE_Y + h; y++) {
            set(level, x0, y, z0, frame);
            set(level, x0 + w - 1, y, z0, frame);
            set(level, x0, y, z0 + d - 1, frame);
            set(level, x0 + w - 1, y, z0 + d - 1, frame);
        }
        // Warm glowing shopfront windows facing the street
        int frontX = faceEast ? x0 + w - 1 : x0;
        int interiorX = faceEast ? frontX - 1 : frontX + 1;
        for (int dz : new int[]{2, 5}) {
            fill(level, frontX, BASE_Y + 2, z0 + dz, frontX, BASE_Y + 3, z0 + dz + 1, Blocks.GLASS.defaultBlockState());
            set(level, interiorX, BASE_Y + 2, z0 + dz, Blocks.SHROOMLIGHT.defaultBlockState());
            fill(level, frontX, BASE_Y + 6, z0 + dz, frontX, BASE_Y + 7, z0 + dz + 1,
                    Blocks.STAINED_GLASS.pick(DyeColor.ORANGE).defaultBlockState());
            set(level, interiorX, BASE_Y + 6, z0 + dz, Blocks.GLOWSTONE.defaultBlockState());
        }
        // Pitched deepslate roof overhang
        fill(level, x0 - 1, BASE_Y + h + 1, z0 - 1, x0 + w, BASE_Y + h + 1, z0 + d, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fill(level, x0 + 1, BASE_Y + h + 2, z0, x0 + w - 2, BASE_Y + h + 2, z0 + d - 1, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
    }

    // =========================================================================
    // THEATER 4B: Dynamic Light Amphitheater Cavern (x=148..184, z=112..156)
    // Used for: Colored Dynamic Lights, Rolling Items, Beams, Mobs, Particles, Entity Shadows
    // =========================================================================
    private static void buildDynamicLightCavern(ServerLevel level) {
        int ox = CAVERN_X, oz = CAVERN_Z;
        int w = 36, l = 42, h = 16;
        BlockState dark = Blocks.DEEPSLATE.defaultBlockState();
        BlockState stone = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState slate = Blocks.DEEPSLATE_BRICKS.defaultBlockState();

        // Dark enclosed cavern hall with central open-air lightning shaft at far end
        fill(level, ox, BASE_Y, oz, ox + w, BASE_Y + h, oz + l, dark);
        fill(level, ox + 1, BASE_Y + 1, oz + 1, ox + w - 1, BASE_Y + h - 1, oz + l - 1, Blocks.AIR.defaultBlockState());
        fill(level, ox + 1, BASE_Y, oz + 1, ox + w - 1, BASE_Y, oz + l - 1, stone);

        // Stepped stone stage stairs descending from z = oz+14 to z = oz+22 for rolling glowing items
        for (int step = 0; step < 5; step++) {
            fill(level, ox + 12, BASE_Y + 1, oz + 10 + step, ox + 24, BASE_Y + 5 - step, oz + 10 + step, slate);
        }

        // Dramatic shadow-catching pillars along both sides of the cavern stage
        for (int z = oz + 14; z <= oz + 34; z += 5) {
            for (int y = BASE_Y + 1; y <= BASE_Y + h - 1; y++) {
                set(level, ox + 10, y, z, slate);
                set(level, ox + 26, y, z, slate);
            }
        }

        // Twin colored beacon bases (blue & crimson) at back corners with narrow sky shafts
        buildColoredBeacon(level, ox + 12, oz + 34, DyeColor.CYAN, h);
        buildColoredBeacon(level, ox + 24, oz + 34, DyeColor.RED, h);

        // Open lightning oculus over center rear stage (x=ox+18, z=oz+32)
        fill(level, ox + 16, BASE_Y + h, oz + 30, ox + 20, BASE_Y + h, oz + 34, Blocks.AIR.defaultBlockState());
    }

    private static void buildColoredBeacon(ServerLevel level, int bx, int bz, DyeColor dye, int roofH) {
        fill(level, bx - 1, BASE_Y, bz - 1, bx + 1, BASE_Y, bz + 1, Blocks.IRON_BLOCK.defaultBlockState());
        set(level, bx, BASE_Y + 1, bz, Blocks.BEACON.defaultBlockState());
        set(level, bx, BASE_Y + 2, bz, Blocks.STAINED_GLASS.pick(dye).defaultBlockState());
        set(level, bx, BASE_Y + roofH, bz, Blocks.AIR.defaultBlockState());
    }

    // =========================================================================
    // THEATER 4C: Scenic Valley, Watchtowers & Aqueduct (x=96..196, z=188..244)
    // Used for: High-Speed Flight + DLSS 2x StatusHud & Act V Blurred Warm Outro Cruise
    // =========================================================================
    private static void buildScenicOverlook(ServerLevel level) {
        int ox = VISTA_X, oz = VISTA_Z;
        BlockState bricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState quartz = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState slate = Blocks.DEEPSLATE_BRICKS.defaultBlockState();

        // Grand arched stone aqueduct spanning x = ox+4..ox+92 at z = oz+24
        for (int x = ox + 4; x <= ox + 92; x++) {
            int lx = x - ox;
            boolean pier = (lx % 12 == 0);
            if (pier) {
                fill(level, x - 1, BASE_Y + 1, oz + 23, x + 1, BASE_Y + 13, oz + 25, bricks);
            }
            // Top aqueduct channel with flowing water catching sunset highlights
            fill(level, x, BASE_Y + 12, oz + 23, x, BASE_Y + 13, oz + 25, bricks);
            set(level, x, BASE_Y + 13, oz + 24, Blocks.WATER.defaultBlockState());
            set(level, x, BASE_Y + 14, oz + 23, slate);
            set(level, x, BASE_Y + 14, oz + 25, slate);
            if (lx % 12 == 6) {
                set(level, x, BASE_Y + 15, oz + 23, Blocks.LANTERN.defaultBlockState());
                set(level, x, BASE_Y + 15, oz + 25, Blocks.LANTERN.defaultBlockState());
            }
        }

        // Twin landmark watchtowers framing the flight corridor
        buildWatchtower(level, ox + 24, oz + 12, 20, bricks, quartz, slate);
        buildWatchtower(level, ox + 72, oz + 36, 22, bricks, quartz, slate);

        // Rolling forested parklands below the flight path for rich shadow/foliage parallax
        for (int x = ox + 6; x <= ox + 90; x += 9) {
            for (int z = oz + 4; z <= oz + 46; z += 11) {
                if (Math.abs(z - (oz + 24)) < 5) continue;
                if (Math.hypot(x - (ox + 24), z - (oz + 12)) < 9) continue;
                if (Math.hypot(x - (ox + 72), z - (oz + 36)) < 9) continue;
                buildSculptedTree(level, x, BASE_Y + 1, z, 6 + ((x + z) & 3), ((x + z) & 1) == 0);
            }
        }
    }

    private static void buildWatchtower(ServerLevel level, int cx, int cz, int h,
                                        BlockState bricks, BlockState trim, BlockState roof) {
        fill(level, cx - 4, BASE_Y + 1, cz - 4, cx + 4, BASE_Y + h, cz + 4, bricks);
        fill(level, cx - 3, BASE_Y + 1, cz - 3, cx + 3, BASE_Y + h - 1, cz + 3, Blocks.AIR.defaultBlockState());
        for (int y = BASE_Y + 4; y <= BASE_Y + h - 4; y += 5) {
            set(level, cx, y, cz - 4, Blocks.GLASS.defaultBlockState());
            set(level, cx, y, cz + 4, Blocks.GLASS.defaultBlockState());
            set(level, cx - 4, y, cz, Blocks.GLASS.defaultBlockState());
            set(level, cx + 4, y, cz, Blocks.GLASS.defaultBlockState());
            set(level, cx, y, cz, Blocks.GLOWSTONE.defaultBlockState());
        }
        // Crown crenellations & glowing beacon spire
        fill(level, cx - 5, BASE_Y + h + 1, cz - 5, cx + 5, BASE_Y + h + 1, cz + 5, trim);
        fill(level, cx - 3, BASE_Y + h + 2, cz - 3, cx + 3, BASE_Y + h + 4, cz + 3, roof);
        set(level, cx, BASE_Y + h + 5, cz, Blocks.SEA_LANTERN.defaultBlockState());
    }

    private static void buildSculptedTree(ServerLevel level, int x, int y0, int z, int height, boolean spruce) {
        BlockState log = spruce ? Blocks.SPRUCE_LOG.defaultBlockState() : Blocks.OAK_LOG.defaultBlockState();
        BlockState leaves = (spruce ? Blocks.SPRUCE_LEAVES : Blocks.OAK_LEAVES).defaultBlockState()
                .setValue(LeavesBlock.PERSISTENT, true);
        for (int dy = 0; dy < height; dy++) set(level, x, y0 + dy, z, log);
        if (spruce) {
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
