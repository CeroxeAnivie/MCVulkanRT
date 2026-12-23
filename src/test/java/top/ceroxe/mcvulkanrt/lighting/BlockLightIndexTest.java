package top.ceroxe.mcvulkanrt.lighting;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlockLightIndexTest {
    @Test void postShapeOnlyInvalidatesDisplayMetadata(){
        var index=new BlockLightIndex();
        int torch=0xffaf30|BlockLightIndex.TORCH_SUPPORT;
        index.set(-1,16,-33,14,torch);
        var before=index.pack();
        index.set(-1,16,-33,14,torch|BlockLightIndex.POST_TORCH);
        assertEquals(before.revision()+1,index.revision());
        assertArrayEquals(before.bytes(),index.pack().bytes());
        var cells=new java.util.ArrayList<String>();
        index.visitDisplayEmitters((x,y,z,kind)->cells.add(x+","+y+","+z+":"+kind));
        assertEquals(java.util.List.of("-1,16,-33:2"),cells);
        index.set(-1,16,-33,14,torch);
        index.visitDisplayEmitters((x,y,z,post)->fail("stale post"));
    }
    @Test void hangingLanternKeepsTheSameNativeBox(){
        var index=new BlockLightIndex();
        index.set(166,106,132,15,0xffbb44);
        var before=index.pack();
        index.set(166,106,132,15,0xffbb44|BlockLightIndex.HANGING_LANTERN);
        assertArrayEquals(before.bytes(),index.pack().bytes());
        var kinds=new java.util.ArrayList<Integer>();
        index.visitDisplayEmitters((x,y,z,kind)->kinds.add(kind));
        assertEquals(java.util.List.of(3),kinds);
        index.set(166,106,132,0);
        index.visitDisplayEmitters((x,y,z,kind)->fail("stale hanging lantern"));
    }
    @Test void rgbUpdatesInvalidateDataWithoutChangingTheSourceCount() {
        var lights=new BlockLightIndex(); lights.set(-1,5,16,15,0x01acfe);
        long revision=lights.revision();
        lights.set(-1,5,16,15,0xfe1201);
        assertEquals(revision+1,lights.revision()); assertEquals(1,lights.sourceCount());
        var b=ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN);
        boolean found=false;
        for(int bucket=0;bucket<=b.getInt(4);bucket++) {
            int record=(4+bucket*8)*4;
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
        index.set(0,-64,0,15); index.set(0,319,0,15);
        revision=index.revision();
        index.removeChunk(0, 0,-4,24);
        assertEquals(revision+1,index.revision());
        index.removeChunk(0, 0,-4,24);
        assertEquals(revision+1,index.revision());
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
                int base = (4 + bucket * 8) * 4;
                assertNotEquals(0, data.getInt(base + 16), "Shader probe must not encounter an empty slot");
                if (data.getInt(base) == x && data.getInt(base + 4) == y && data.getInt(base + 8) == z) break;
                bucket = (bucket + 1) & mask;
            }
        }
        index.replaceSection(-2, -4, 2, null);
        assertEquals(expected.size() - 4096, index.sourceCount());
    }

    private static Map<String, Integer> unpack(BlockLightIndex.Packed packed) {
        var data = ByteBuffer.wrap(packed.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BlockLightIndex.MAGIC, data.getInt());
        int mask = data.getInt(), sources = data.getInt(), sections = data.getInt();
        Map<String, Integer> result = new HashMap<>();
        int foundSections = 0;
        for (int bucket = 0; bucket <= mask; bucket++) {
            int base = (4 + bucket * 8) * 4, count = data.getInt(base + 16);
            if (count == 0) continue;
            foundSections++;
            int x = data.getInt(base) * 16, y = data.getInt(base + 4) * 16, z = data.getInt(base + 8) * 16;
            int offset = data.getInt(base + 12) * 4;
            for (int i = 0; i < count; i++) {
                int source = data.getInt(offset + i * 8);
                assertNull(result.put((x + (source & 15)) + "," + (y + ((source >> 4) & 15)) + "," + (z + ((source >> 8) & 15)), source >> 12));
            }
        }
        assertEquals(sources, result.size()); assertEquals(sections, foundSections);
        return result;
    }
}
