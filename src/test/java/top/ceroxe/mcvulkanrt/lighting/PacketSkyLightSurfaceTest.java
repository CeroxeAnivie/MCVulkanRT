package top.ceroxe.mcvulkanrt.lighting;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Random;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.ticks.ProtoChunkTicks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PacketSkyLightSurfaceTest {
    private static final Heightmap.Types SURFACE = Heightmap.Types.WORLD_SURFACE;
    private static MethodHandle vanillaEdge, writeEdge;

    @BeforeAll static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var lookup = MethodHandles.privateLookupIn(ChunkSkyLightSources.class, MethodHandles.lookup());
        vanillaEdge = lookup.findStatic(ChunkSkyLightSources.class, "isEdgeOccluded",
                MethodType.methodType(boolean.class, BlockState.class, BlockState.class));
        writeEdge = lookup.findVirtual(ChunkSkyLightSources.class, "set", MethodType.methodType(void.class, int.class, int.class));
    }

    @Test void mixedTerrainMatchesEveryColumnOfVanillaAcrossWorldHeights() {
        for (int[] bounds : new int[][] { {-64, 384}, {0, 256}, {32, 80}, {-128, 32}, {-16, 16} }) {
            var chunk = chunk(bounds[0], bounds[1]);
            var random = new Random(0x26_02_5aL);
            BlockState[] states = { Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState(),
                    Blocks.WATER.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(),
                    Blocks.TINTED_GLASS.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState(),
                    slab(SlabType.TOP), slab(SlabType.BOTTOM), Blocks.GLASS_PANE.defaultBlockState() };
            for (int i = 1; i < 256; i++) {
                int x = i & 15, z = i >> 4;
                int top = bounds[0] + random.nextInt(bounds[1]);
                for (int y = bounds[0]; y <= top; y++) {
                    if (y == top || random.nextInt(9) == 0) put(chunk, x, y, z, states[random.nextInt(states.length)]);
                }
            }
            put(chunk, 15, chunk.getMaxY(), 15, Blocks.STONE.defaultBlockState());
            var actual = compareAll(chunk, prime(chunk));
            assertEquals(Integer.MIN_VALUE, actual.getLowestSourceY(0, 0));
            assertEquals(chunk.getMaxY() + 1, actual.getLowestSourceY(15, 15));
        }
    }

    @Test void sectionBoundariesKeepVanillaAirSkipAndOpposingFaceRules() {
        var chunk = chunk(-64, 96);
        put(chunk, 0, -32, 0, slab(SlabType.BOTTOM));
        put(chunk, 1, -32, 0, slab(SlabType.TOP));
        put(chunk, 2, -64, 0, Blocks.STONE.defaultBlockState());
        put(chunk, 3, -17, 0, slab(SlabType.BOTTOM));
        put(chunk, 3, -18, 0, slab(SlabType.TOP));
        put(chunk, 4, 31, 0, Blocks.GLASS.defaultBlockState());
        var emptyBelow = compareAll(chunk, prime(chunk));
        assertEquals(Integer.MIN_VALUE, emptyBelow.getLowestSourceY(0, 0));
        assertEquals(-63, emptyBelow.getLowestSourceY(2, 0));
        // A block in a different column makes the section below nonempty. Vanilla now
        // tests the underside of the bottom slab against air at the section boundary.
        put(chunk, 9, -40, 2, Blocks.GLASS.defaultBlockState());
        var occupiedBelow = compareAll(chunk, prime(chunk));
        assertEquals(-32, occupiedBelow.getLowestSourceY(0, 0));
    }

    @Test void aHighSpireDoesNotTriggerAirEdgeTestsInTheOther255Columns() {
        var chunk = chunk(-64, 384);
        for (int i = 0; i < 256; i++) put(chunk, i & 15, -64, i >> 4, Blocks.STONE.defaultBlockState());
        put(chunk, 15, 319, 15, Blocks.STONE.defaultBlockState());
        int[] edgeTests = {0};
        long[] raw = prime(chunk);
        var actual = new ChunkSkyLightSources(chunk);
        assertTrue(PacketSkyLightSurface.tryFill(true, chunk, raw, (i, y) -> set(actual, i, y), (above, below) -> {
            edgeTests[0]++;
            return occludes(above, below);
        }));
        assertEquals(256, edgeTests[0]);
        assertSameEdges(chunk, actual);
    }

    @Test void remoteMissingMalformedAndStaleMapsLeaveEveryOutputUntouched() {
        var chunk = chunk(-64, 48);
        put(chunk, 12, -64, 4, Blocks.STONE.defaultBlockState());
        put(chunk, 12, -20, 4, Blocks.STONE.defaultBlockState());
        var writer = (PacketSkyLightSurface.Destination) (i, y) -> fail("fallback wrote column " + i);
        var edge = (java.util.function.BiPredicate<BlockState, BlockState>) (a, b) -> fail("fallback began scan");
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, new long[0], writer, edge));
        long[] raw = prime(chunk);
        assertFalse(PacketSkyLightSurface.tryFill(false, chunk, raw, writer, edge));
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, null, writer, edge));
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, Arrays.copyOf(raw, raw.length - 1), writer, edge));
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, new long[raw.length], writer, edge));
        // Both the installed map AND the packet agree. Length/range checks or just testing the
        // claimed top can't catch a stale low value that happens to point at a second solid block.
        for (int bad : new int[] {1, 0, 34, 48, 63}) {
            var corrupt = raw.clone();
            new SimpleBitStorage(Mth.ceillog2(chunk.getHeight() + 1), 256, corrupt).set(12 + 16 * 4, bad);
            chunk.setHeightmap(SURFACE, corrupt);
            assertFalse(PacketSkyLightSurface.tryFill(true, chunk, corrupt, writer, edge), "raw offset " + bad);
        }
        chunk.setHeightmap(SURFACE, raw);
        compareAll(chunk, raw);
    }

    @Test void emptyChunksUseTheVanillaBulkFill() {
        var chunk = chunk(-64, 384);
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, prime(chunk), (i, y) -> fail(), (a, b) -> fail()));
        var vanilla = new ChunkSkyLightSources(chunk);
        vanilla.fillFrom(chunk);
        for (int i = 0; i < 256; i++) assertEquals(Integer.MIN_VALUE, vanilla.getLowestSourceY(i & 15, i >> 4));
    }

    @Test void decodedLocalAndGlobalPalettesMatchEveryColumn() {
        var wire = Blocks.REDSTONE_WIRE.getStateDefinition().getPossibleStates();
        for (int colors : new int[] {2, 18, 35, 70, 130, 260}) {
            var chunk = chunk(-16, 16);
            var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            // Stone gets local ID zero. Air is inserted on resize, before the other entries.
            var source = new PalettedContainer<>(Blocks.STONE.defaultBlockState(), strategy);
            for (int i = 0; i < 4096; i++) source.set(i & 15, i >> 8, (i >> 4) & 15, Blocks.AIR.defaultBlockState());
            for (int i = 0; i < colors; i++) source.set(i & 15, i >> 8, (i >> 4) & 15, wire.get(i));
            for (int i = 0; i < 256; i += 5) source.set(i & 15, 2 + i % 14, i >> 4, slab(SlabType.BOTTOM));
            var decoded = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy);
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                source.write(buffer);
                decoded.read(buffer);
            } finally {
                buffer.release();
            }
            int expectedBits = colors > 256 ? Mth.ceillog2(Block.BLOCK_STATE_REGISTRY.size()) : Math.max(4, Mth.ceillog2(colors + 3));
            assertEquals(expectedBits, decoded.bitsPerEntry());
            chunk.getSections()[0] = new LevelChunkSection(decoded, null);
            compareAll(chunk, prime(chunk));
        }
    }

    @Test void noncanonicalAirInSkippedPrefixFallsBackBeforeWriting() {
        var chunk = chunk(-64, 32);
        put(chunk, 0, -64, 0, Blocks.STONE.defaultBlockState());
        put(chunk, 15, -33, 15, Blocks.GLASS.defaultBlockState());
        for (var air : new Block[] {Blocks.CAVE_AIR, Blocks.VOID_AIR}) {
            put(chunk, 14, -33, 15, air.defaultBlockState());
            assertFalse(PacketSkyLightSurface.tryFill(true, chunk, prime(chunk), (i, y) -> fail(), (a, b) -> fail()));
        }
    }

    @Test void unfamiliarContainerFallsBackBeforeWriting() {
        var chunk = chunk(0, 16);
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        chunk.getSections()[0] = new LevelChunkSection(new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy) {}, null);
        put(chunk, 1, 4, 8, Blocks.STONE.defaultBlockState());
        assertFalse(PacketSkyLightSurface.tryFill(true, chunk, prime(chunk), (i, y) -> fail(), (a, b) -> fail()));
    }

    private static ChunkSkyLightSources compareAll(ProtoChunk chunk, long[] raw) {
        var actual = new ChunkSkyLightSources(chunk);
        assertTrue(PacketSkyLightSurface.tryFill(true, chunk, raw, (i, y) -> set(actual, i, y), PacketSkyLightSurfaceTest::occludes));
        assertSameEdges(chunk, actual);
        return actual;
    }

    private static void assertSameEdges(ProtoChunk chunk, ChunkSkyLightSources actual) {
        var vanilla = new ChunkSkyLightSources(chunk);
        vanilla.fillFrom(chunk);
        for (int i = 0; i < 256; i++) {
            int x = i & 15, z = i >> 4;
            assertEquals(vanilla.getLowestSourceY(x, z), actual.getLowestSourceY(x, z), "column " + x + "," + z);
        }
        assertEquals(vanilla.getHighestLowestSourceY(), actual.getHighestLowestSourceY());
    }

    private static ProtoChunk chunk(int minY, int height) {
        var bounds = LevelHeightAccessor.create(minY, height);
        var sections = new LevelChunkSection[bounds.getSectionsCount()];
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        for (int i = 0; i < sections.length; i++) {
            // Neither vanilla sky sources nor WORLD_SURFACE reads a biome or loads a world.
            sections[i] = new LevelChunkSection(new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy), null);
        }
        return new ProtoChunk(new ChunkPos(-17, 23), UpgradeData.EMPTY, sections, new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), bounds, null, null);
    }

    private static long[] prime(ProtoChunk chunk) {
        Heightmap.primeHeightmaps(chunk, EnumSet.of(SURFACE));
        return chunk.getOrCreateHeightmapUnprimed(SURFACE).getRawData().clone();
    }

    private static void put(ProtoChunk chunk, int x, int y, int z, BlockState state) {
        chunk.getSection(chunk.getSectionIndex(y)).setBlockState(x, y & 15, z, state);
    }

    private static BlockState slab(SlabType type) { return Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, type); }

    private static boolean occludes(BlockState above, BlockState below) {
        try { return (boolean) vanillaEdge.invokeExact(above, below); }
        catch (Throwable t) { throw new AssertionError(t); }
    }

    private static void set(ChunkSkyLightSources target, int i, int y) {
        try { writeEdge.invokeExact(target, i, y); }
        catch (Throwable t) { throw new AssertionError(t); }
    }
}
