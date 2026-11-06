package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlockLightIndexTest {
    @Test void unchangedFramesReuseNativeShapesAndOnlyDirtySectionsRebuild() {
        var index = new BlockLightIndex();
        index.set(15, 64, 0, 15);
        index.set(16, 64, 0, 12);
        index.set(96, 64, 0, 10);
        var shape = new net.minecraft.world.phys.AABB(0, 0, 0, 1, 1, 1);
        var first = index.sceneLights(null, 0, (x,y,z) -> shape);
        assertEquals(18, first.size());
        for (int frame = 0; frame < 100; frame++)
            assertSame(first, index.sceneLights(null, frame, (x,y,z) -> { throw new AssertionError("Stable frame re-queried MC"); }));
        assertEquals(3, index.emitterShapeQueries());
        assertEquals(3, index.sceneSectionBuilds());
        // A non-emitting neighbor can change a connected source shape across the section border.
        index.shapeChanged(15, 64, 0);
        var second = index.sceneLights(null, 0, (x,y,z) -> shape);
        assertEquals(first, second);
        assertEquals(5, index.emitterShapeQueries());
        assertEquals(5, index.sceneSectionBuilds());
        var range = new BlockLightIndex.SectionRange(0, 4, 0, 0, 4, 0);
        assertEquals(6, index.sceneLights(range, 0, (x,y,z) -> { throw new AssertionError("Range changed shapes"); }).size());
        index.removeChunk(0, 0);
        assertTrue(index.sceneLights(range, 0, (x,y,z) -> shape).isEmpty());
        assertEquals(12, index.sceneLights(null, 0, (x,y,z) -> shape).size());
        index.clear();
        assertTrue(index.sceneLights(null, 0, (x,y,z) -> shape).isEmpty());
    }

    @Test void transitionsNeverReuseAnEarlierIntensityAndRetireRemovedSources() {
        var index = new BlockLightIndex();
        var shape = new net.minecraft.world.phys.AABB(0, 0, 0, 1, 1, 1);
        index.set(0, 0, 0, 15);
        var initial = index.sceneLights(null, 0, (x,y,z) -> shape);
        index.setSmooth(0, 0, 0, 0, 0xffffff, 0);
        var half = index.sceneLights(null, LightTransition.DURATION_NS / 2, (x,y,z) -> shape);
        assertEquals(6, half.size());
        assertTrue(half.stream().mapToDouble(top.ceroxe.rt.renderer.api.SceneLight::intensity).sum()
                < initial.stream().mapToDouble(top.ceroxe.rt.renderer.api.SceneLight::intensity).sum());
        var retired = index.sceneLights(null, LightTransition.DURATION_NS + 1, (x,y,z) -> shape);
        assertTrue(retired.isEmpty());
        assertSame(retired, index.sceneLights(null, LightTransition.DURATION_NS + 2, (x,y,z) -> shape));
    }
    @Test void rtxptEmitterSamplesStayOutsideTheSourceAndConservePowerWithStableDistinctIds() {
        var index=new BlockLightIndex();
        index.set(-20_000_000,64,1,14);index.set(13_554_432,64,1,14);
        var shape=new net.minecraft.world.phys.AABB(.4375,0,.4375,.5625,.625,.5625);
        var lights=index.sceneLights(null,0,(x,y,z)->shape);
        assertEquals(12,lights.size());
        assertEquals(12,lights.stream().map(top.ceroxe.rt.renderer.api.SceneLight::id).distinct().count(),"Signed positions must not alias");
        for(var light:lights) {
            assertTrue(light.id()<(1L<<62),"Dynamic light namespace is reserved");
            assertTrue(light.castsShadow());
            double localX=light.x()-(light.x()<0?-20_000_000:13_554_432),localY=light.y()-64,localZ=light.z()-1;
            assertTrue(localX<shape.minX || localX>shape.maxX || localY<shape.minY || localY>shape.maxY || localZ<shape.minZ || localZ>shape.maxZ);
        }
        assertEquals(2*14*14*.12,lights.stream().mapToDouble(top.ceroxe.rt.renderer.api.SceneLight::intensity).sum(),1e-5);
        assertEquals(lights,index.sceneLights(null,0,(x,y,z)->shape));
        index.removeChunk(-20_000_000>>4,1>>4);
        assertEquals(6,index.sceneLights(null,0,(x,y,z)->shape).size());
        index.clear();assertTrue(index.sceneLights(null,0,(x,y,z)->shape).isEmpty());
    }
    @Test void rgbUpdatesInvalidateDataWithoutChangingTheSourceCount() {
        var lights=new BlockLightIndex(); lights.set(-1,5,16,15,0x01acfe);
        long revision=lights.revision();
        lights.set(-1,5,16,15,0xfe1201);
        assertEquals(revision+1,lights.revision()); assertEquals(1,lights.sourceCount());
        var b=ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN);
        boolean found=false;
        for(int bucket=0;bucket<=b.getInt(4);bucket++) {
            int record=(BlockLightIndex.HEADER_WORDS+bucket*8)*4;
            if(b.getInt(record+16)==0) continue;
            int offset=b.getInt(record+12)*4;
            assertEquals(0xfe1201,b.getInt(offset+4)); found=true;
        }
        assertTrue(found);
    }
    @Test void uploadRangeKeepsAllInRangeSourcesAndPreservesTheFullIndex() {
        var index = new BlockLightIndex();
        index.set(-17, -17, -17, 14); index.set(-16, -16, -16, 15);
        index.set(31, 31, 31, 7); index.set(32, 32, 32, 6);
        byte[] dense = new byte[4096]; java.util.Arrays.fill(dense, (byte)15);
        index.replaceSection(0, 0, 0, dense);
        var range = new BlockLightIndex.SectionRange(-1, -1, -1, 1, 1, 1);
        var packed = index.pack(range);
        var sources = unpack(packed);
        assertEquals(4098, sources.size());
        assertEquals(15, sources.get("-16,-16,-16")); assertEquals(7, sources.get("31,31,31"));
        assertFalse(sources.containsKey("-17,-17,-17")); assertFalse(sources.containsKey("32,32,32"));
        assertEquals(4100, index.sourceCount()); assertEquals(4100, unpack(index.pack()).size());
        index.set(31, 31, 31, 0);
        assertEquals(4097, unpack(index.pack(range)).size());
        assertTrue(unpack(index.pack(new BlockLightIndex.SectionRange(100, 100, 100, 101, 101, 101))).isEmpty());
    }

    @Test void stateChangesUnloadAndWorldResetRemoveSources() {
        var index = new BlockLightIndex();
        index.set(-1, -63, 16, 14);
        long revision = index.revision();
        index.set(-1, -63, 16, 14);
        assertEquals(revision, index.revision());
        assertEquals(14, unpack(index.pack()).get("-1,-63,16"));
        index.set(-1, -63, 16, 7);
        assertEquals(7, unpack(index.pack()).get("-1,-63,16"));
        index.set(-1, -63, 16, 0);
        assertEquals(0, index.sourceCount());
        assertEquals(0, index.sectionCount());
        index.set(0, 20, 0, 15); index.set(16, 20, 0, 15);
        index.removeChunk(0, 0);
        assertEquals(Map.of("16,20,0", 15), unpack(index.pack()));
        index.clear();
        assertTrue(unpack(index.pack()).isEmpty());
    }

    @Test void completeDenseSectionAndHashCollisionsAreNotTruncated() {
        var index = new BlockLightIndex();
        byte[] levels = new byte[4096]; java.util.Arrays.fill(levels, (byte)15);
        index.replaceSection(-2, -4, 2, levels);
        Map<String, Integer> expected = new HashMap<>();
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
            expected.put((x - 32) + "," + (y - 64) + "," + (z + 32), 15);
        }
        var random = new Random(20261026);
        for (int i = 0; i < 1000; i++) {
            int x = random.nextInt(-10000, 10000), y = random.nextInt(-64, 320), z = random.nextInt(-10000, 10000);
            int level = random.nextInt(1, 16);
            index.set(x, y, z, level); expected.put(x + "," + y + "," + z, level);
        }
        var packed = index.pack();
        assertEquals(expected, unpack(packed));
        assertEquals(expected.size(), packed.sources());
        var data = ByteBuffer.wrap(packed.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        int mask = data.getInt(4);
        for (var source : expected.keySet()) {
            var coordinates = source.split(",");
            int x = Integer.parseInt(coordinates[0]) >> 4, y = Integer.parseInt(coordinates[1]) >> 4, z = Integer.parseInt(coordinates[2]) >> 4;
            int bucket = BlockLightIndex.hash(x, y, z) & mask;
            while (true) {
                int base = (BlockLightIndex.HEADER_WORDS + bucket * 8) * 4;
                assertNotEquals(0, data.getInt(base + 16), "Shader probe must not encounter an empty slot");
                if (data.getInt(base) == x && data.getInt(base + 4) == y && data.getInt(base + 8) == z) break;
                bucket = (bucket + 1) & mask;
            }
        }
        index.replaceSection(-2, -4, 2, null);
        assertEquals(expected.size() - 4096, index.sourceCount());
    }

    @Test void sparseReceiverRangeAndOffscreenChangesRetainIdenticalSourceSnapshot() {
        var index=new BlockLightIndex();index.set(1,1,1,15,0xff0000);
        BlockLightIndex.EmitterBounds bounds=(x,y,z)->new net.minecraft.world.phys.AABB(0,0,0,1,1,1);
        var original=index.sparseSources(new BlockLightIndex.SectionRange(0,0,0,0,0,0),0,bounds);
        var expanded=new BlockLightIndex.SectionRange(-1,-1,-1,1,1,1);
        assertSame(original,index.sparseSources(expanded,1,bounds));
        index.set(1000,1,1,12);
        assertSame(original,index.sparseSources(expanded,2,bounds));
        index.setSmooth(1000,1,1,8,0xffffff,3);
        assertSame(original,index.sparseSources(expanded,4,bounds));
        index.set(1,1,1,14,0x00ff00);
        var changed=index.sparseSources(expanded,5,bounds);
        assertNotSame(original,changed);assertEquals(1,changed.size());
        assertEquals(original.getFirst().id(),changed.getFirst().id());
        assertEquals(1,changed.getFirst().green());
        index.set(17,1,1,13);
        assertEquals(2,index.sparseSources(expanded,6,bounds).size());
        assertEquals(1,index.sparseSources(new BlockLightIndex.SectionRange(0,0,0,0,0,0),7,bounds).size());
    }

    @Test void unrelatedChunkUnloadRetainsSparseSnapshotButSelectedUnloadRemovesItsSources() {
        var index=new BlockLightIndex();index.set(1,1,1,15);index.set(1000,1,1,12);
        var range=new BlockLightIndex.SectionRange(0,0,0,0,0,0);
        BlockLightIndex.EmitterBounds bounds=(x,y,z)->new net.minecraft.world.phys.AABB(0,0,0,1,1,1);
        var original=index.sparseSources(range,0,bounds);
        assertEquals(1,original.size());
        index.removeChunk(1000>>4,0);
        assertSame(original,index.sparseSources(range,1,bounds));
        index.removeChunk(2000,2000);
        assertSame(original,index.sparseSources(range,2,bounds));
        index.removeChunk(0,0);
        var empty=index.sparseSources(range,3,bounds);
        assertNotSame(original,empty);assertTrue(empty.isEmpty());
        index.set(1,1,1,15);
        var reloaded=index.sparseSources(range,4,bounds);
        assertEquals(1,reloaded.size());assertNotEquals(original.getFirst().id(),reloaded.getFirst().id());
    }

    private static Map<String, Integer> unpack(BlockLightIndex.Packed packed) {
        var data = ByteBuffer.wrap(packed.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BlockLightIndex.MAGIC, data.getInt());
        int mask = data.getInt(), sources = data.getInt(), sections = data.getInt();
        Map<String, Integer> result = new HashMap<>();
        int foundSections = 0;
        for (int bucket = 0; bucket <= mask; bucket++) {
            int base = (BlockLightIndex.HEADER_WORDS + bucket * 8) * 4, count = data.getInt(base + 16);
            if (count == 0) continue;
            foundSections++;
            int x = data.getInt(base) * 16, y = data.getInt(base + 4) * 16, z = data.getInt(base + 8) * 16;
            int offset = data.getInt(base + 12) * 4;
            for (int i = 0; i < count; i++) {
                int source = data.getInt(offset + i * BlockLightIndex.STRIDE * 4);
                assertNull(result.put((x + (source & 15)) + "," + (y + ((source >> 4) & 15)) + "," + (z + ((source >> 8) & 15)), source >> 12));
            }
        }
        assertEquals(sources, result.size()); assertEquals(sections, foundSections);
        return result;
    }
}
