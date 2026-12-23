package top.ceroxe.mcvulkanrt.lighting;

import it.unimi.dsi.fastutil.shorts.Short2IntOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2IntMaps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/** Sparse, client-owned native block emitters. No whitelist and no nearest-N truncation. */
public final class BlockLightIndex {
    // The high bits travel with the color but are not color channels.
    public static final int LAVA_PATCH=1<<24;
    public static final int TORCH_SUPPORT=1<<25;
    public static final int SOLID_EMITTER=1<<26;
    public static final int POST_TORCH=1<<27;
    private static final int DISPLAY_BITS=SOLID_EMITTER|POST_TORCH;
    // Display bits are a two-bit kind, independent of the native support flags.
    public static final int HANGING_LANTERN=DISPLAY_BITS;
    private static final int SOURCE_BITS=0xffffff|LAVA_PATCH|TORCH_SUPPORT|DISPLAY_BITS;
    public static final int MAGIC = 0x4d434c32;
    private final Map<Section, Short2IntOpenHashMap> sections = new HashMap<>();
    private long revision;
    private int sources;
    public record Section(int x, int y, int z) {}
    /** Inclusive source-section range; receiver geometry supplies the bounds, not the camera. */
    public record SectionRange(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean containsPosition(double x, double y, double z) {
            return x >= minX * 16.0 && x < (maxX + 1.0) * 16
                    && y >= minY * 16.0 && y < (maxY + 1.0) * 16
                    && z >= minZ * 16.0 && z < (maxZ + 1.0) * 16;
        }

        public boolean contains(Section section) {
            return section.x >= minX && section.x <= maxX && section.y >= minY && section.y <= maxY
                    && section.z >= minZ && section.z <= maxZ;
        }
    }
    public record Packed(byte[] bytes, int sources, int sections, long revision) {}

    public long revision() { return revision; }
    public int sourceCount() { return sources; }
    public int sectionCount() { return sections.size(); }
    @FunctionalInterface public interface EmitterVisitor { void accept(int x,int y,int z,int kind); }
    public void visitDisplayEmitters(EmitterVisitor visitor){
        for(var entry:sections.entrySet()){
            var s=entry.getKey();
            for(var it=Short2IntMaps.fastIterator(entry.getValue());it.hasNext();){
                var e=it.next();
                int display=(e.getIntValue()>>>4)&DISPLAY_BITS;
                if(display==0)continue;
                int local=e.getShortKey();
                visitor.accept(s.x*16+(local&15),s.y*16+((local>>4)&15),s.z*16+(local>>8),display>>>26);
            }
        }
    }
    public int level(int x, int y, int z) {
        var data = sections.get(new Section(x >> 4, y >> 4, z >> 4));
        return data == null ? 0 : data.get((short)((x & 15) | ((y & 15) << 4) | ((z & 15) << 8))) & 15;
    }

    public void set(int x, int y, int z, int level) {
        set(x,y,z,level,0xffffff);
    }
    public void set(int x, int y, int z, int level, int rgb) {
        if (level < 0 || level > 15) throw new IllegalArgumentException("Native emission must be 0..15");
        var key = new Section(x >> 4, y >> 4, z >> 4);
        var data = sections.get(key);
        short local = (short)((x & 15) | ((y & 15) << 4) | ((z & 15) << 8));
        int previous = data == null ? 0 : data.get(local);
        int next = level == 0 ? 0 : level | ((rgb & SOURCE_BITS) << 4);
        if (previous == next) return;
        if (data == null) { data = new Short2IntOpenHashMap(); sections.put(key, data); }
        if (level == 0) { data.remove(local); sources--; if (data.isEmpty()) sections.remove(key); }
        else { data.put(local, next); if (previous == 0) sources++; }
        revision++;
    }

    public void replaceSection(int x, int y, int z, byte[] levels) {
        replaceSection(x,y,z,levels,null);
    }
    public void replaceSection(int x, int y, int z, byte[] levels, int[] colors) {
        var key = new Section(x, y, z);
        if(levels==null){
            var previous=sections.remove(key);
            if(previous!=null){sources-=previous.size();revision++;}
            return;
        }
        var next = new Short2IntOpenHashMap();
        if (levels != null) {
            if (levels.length != 4096) throw new IllegalArgumentException("Section must contain 4096 levels");
            if (colors != null && colors.length != 4096) throw new IllegalArgumentException("Section must contain 4096 colors");
            for (int i = 0; i < levels.length; i++) {
                int level = levels[i];
                if (level < 0 || level > 15) throw new IllegalArgumentException("Native emission must be 0..15");
                if (level != 0) next.put((short)i, level | (((colors == null ? 0xffffff : colors[i]) & SOURCE_BITS)<<4));
            }
        }
        var previous = sections.get(key);
        if (next.isEmpty() && previous == null || next.equals(previous)) return;
        sources += next.size() - (previous == null ? 0 : previous.size());
        if (next.isEmpty()) sections.remove(key); else sections.put(key, next);
        revision++;
    }

    public void removeChunk(int x, int z, int minSectionY, int sectionCount) {
        if (sections.isEmpty()) return;
        int before = sources;
        for (int i = 0; i < sectionCount; i++) {
            var removed = sections.remove(new Section(x, minSectionY + i, z));
            if (removed != null) sources -= removed.size();
        }
        if (sources != before) revision++;
    }

    public void clear() {
        if (!sections.isEmpty()) { sections.clear(); sources = 0; revision++; }
    }

    public Packed pack() {
        return pack(null);
    }

    public Packed pack(SectionRange range) {
        int selectedSections = 0, selectedSources = 0;
        for (var entry : sections.entrySet()) {
            if (range == null || range.contains(entry.getKey())) {
                selectedSections++; selectedSources = Math.addExact(selectedSources, entry.getValue().size());
            }
        }
        int buckets = 2;
        while (buckets < selectedSections * 2L) buckets = Math.multiplyExact(buckets, 2);
        int words = Math.addExact(Math.addExact(4, Math.multiplyExact(buckets, 8)), Math.multiplyExact(selectedSources,2));
        byte[] bytes = new byte[Math.multiplyExact(words, 4)];
        var output = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(0, MAGIC).putInt(4, buckets - 1).putInt(8, selectedSources).putInt(12, selectedSections);
        int cursor = 4 + buckets * 8;
        for (var entry : sections.entrySet()) {
            var s = entry.getKey();
            if (range != null && !range.contains(s)) continue;
            int bucket = hash(s.x, s.y, s.z) & (buckets - 1);
            while (output.getInt((4 + bucket * 8 + 4) * 4) != 0) bucket = (bucket + 1) & (buckets - 1);
            int base = (4 + bucket * 8) * 4;
            output.putInt(base, s.x).putInt(base + 4, s.y).putInt(base + 8, s.z);
            output.putInt(base + 12, cursor).putInt(base + 16, entry.getValue().size());
            int maximum = 0;
            // Reuse the primitive entry cursor instead of allocating one wrapper per emitter.
            for (var lights = Short2IntMaps.fastIterator(entry.getValue()); lights.hasNext();) {
                var light = lights.next();
                int level = light.getIntValue() & 15; maximum = Math.max(maximum, level);
                output.putInt(cursor++ * 4, Short.toUnsignedInt(light.getShortKey()) | (level << 12));
                output.putInt(cursor++ * 4, (light.getIntValue() >>> 4)&~DISPLAY_BITS);
            }
            output.putInt(base + 20, maximum);
        }
        return new Packed(bytes, selectedSources, selectedSections, revision);
    }

    public static int hash(int x, int y, int z) {
        int value = x * 73856093 ^ y * 19349663 ^ z * 83492791;
        value ^= value >>> 16;
        return value;
    }
}
