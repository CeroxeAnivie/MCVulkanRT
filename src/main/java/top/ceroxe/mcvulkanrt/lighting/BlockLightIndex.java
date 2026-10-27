package top.ceroxe.mcvulkanrt.lighting;

import it.unimi.dsi.fastutil.shorts.Short2IntOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2IntMaps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/** Sparse, client-owned native block emitters. No whitelist and no nearest-N truncation. */
public final class BlockLightIndex {
    public static final int MAGIC = 0x4d434c36, HEADER_WORDS = 16, STRIDE = 6;
    public static final int TIMELINE_MAGIC = 0x4d434c37, TIMELINE_STRIDE = 8;
    private final Map<Section, Short2IntOpenHashMap> sections = new HashMap<>();
    private final Map<Section, Map<Short, LightTransition>> transitions = new HashMap<>();
    private final Map<Section, Object> contentVersions = new HashMap<>();
    private long revision;
    private int sources;
    private Map<Section,Integer> linkedRecords=Map.of();
    private SectionLightLinks cachedLinks;
    public record Section(int x, int y, int z) {}
    /** Inclusive source-section range; receiver geometry supplies the bounds, not the camera. */
    public record SectionRange(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean contains(Section section) {
            return section.x >= minX && section.x <= maxX && section.y >= minY && section.y <= maxY
                    && section.z >= minZ && section.z <= maxZ;
        }
    }
    public record Packed(byte[] bytes, int sources, int sections, long revision) {}

    public long revision() { return revision; }
    public int sourceCount() { return sources; }
    public int sectionCount() { return sections.size(); }
    public boolean transitioning() { return !transitions.isEmpty(); }
    public int level(int x, int y, int z) {
        var data = sections.get(new Section(x >> 4, y >> 4, z >> 4));
        return data == null ? 0 : data.get((short)((x & 15) | ((y & 15) << 4) | ((z & 15) << 8))) & 15;
    }

    public void set(int x, int y, int z, int level) {
        set(x,y,z,level,0xffffff);
    }
    public void set(int x, int y, int z, int level, int rgb) {
        removeTransition(new Section(x >> 4, y >> 4, z >> 4), local(x,y,z));
        setValue(x,y,z,level,rgb);
    }
    /** Live mutations interpolate only emission, while the authoritative block state changes immediately. */
    public void setSmooth(int x, int y, int z, int level, int rgb, long now) {
        var key = new Section(x >> 4, y >> 4, z >> 4);
        short local = local(x,y,z);
        var values = sections.get(key);
        int previous = values == null ? 0 : values.get(local);
        int next = level == 0 ? 0 : level | ((rgb & 0xffffff) << 4);
        if (previous == next) return;
        var changes = transitions.get(key);
        var active = changes == null ? null : changes.get(local);
        var from = active == null ? LightTransition.Sample.of(previous & 15, previous >>> 4) : active.sample(now);
        setValue(x,y,z,level,rgb);
        transitions.computeIfAbsent(key, ignored -> new HashMap<>()).put(local,
                new LightTransition(from, LightTransition.Sample.of(level,rgb), now));
        touch(key);
    }
    private static short local(int x, int y, int z) { return (short)((x & 15) | ((y & 15) << 4) | ((z & 15) << 8)); }
    private void removeTransition(Section key, short local) {
        var changes = transitions.get(key);
        if (changes != null) {
            boolean removed = changes.remove(local)!=null;
            if (changes.isEmpty()) transitions.remove(key);
            if (removed) { revision++; touch(key); }
        }
    }
    private void setValue(int x, int y, int z, int level, int rgb) {
        if (level < 0 || level > 15) throw new IllegalArgumentException("Native emission must be 0..15");
        var key = new Section(x >> 4, y >> 4, z >> 4);
        var data = sections.get(key);
        short local = (short)((x & 15) | ((y & 15) << 4) | ((z & 15) << 8));
        int previous = data == null ? 0 : data.get(local);
        int next = level == 0 ? 0 : level | ((rgb & 0xffffff) << 4);
        if (previous == next) return;
        if (data == null) { data = new Short2IntOpenHashMap(); sections.put(key, data); }
        if (level == 0) { data.remove(local); sources--; if (data.isEmpty()) sections.remove(key); }
        else { data.put(local, next); if (previous == 0) sources++; }
        revision++;
        touch(key);
    }

    private void touch(Section key) {
        // Identity witnesses every target/trajectory mutation without rescanning emitter maps.
        // Only live source/transition sections retain a token; different indices never alias.
        if (sections.containsKey(key) || transitions.containsKey(key)) contentVersions.put(key, new Object());
        else contentVersions.remove(key);
    }

    public void replaceSection(int x, int y, int z, byte[] levels) {
        replaceSection(x,y,z,levels,null);
    }
    public void replaceSection(int x, int y, int z, byte[] levels, int[] colors) {
        var key = new Section(x, y, z);
        var next = new Short2IntOpenHashMap();
        if (levels != null) {
            if (levels.length != 4096) throw new IllegalArgumentException("Section must contain 4096 levels");
            if (colors != null && colors.length != 4096) throw new IllegalArgumentException("Section must contain 4096 colors");
            for (int i = 0; i < levels.length; i++) {
                int level = levels[i];
                if (level < 0 || level > 15) throw new IllegalArgumentException("Native emission must be 0..15");
                if (level != 0) next.put((short)i, level | (((colors == null ? 0xffffff : colors[i]) & 0xffffff)<<4));
            }
        }
        var previous = sections.get(key);
        boolean transitionRemoved=transitions.remove(key)!=null;
        if (next.isEmpty() && previous == null || next.equals(previous)) {
            if(transitionRemoved) { revision++; touch(key); }
            return;
        }
        sources += next.size() - (previous == null ? 0 : previous.size());
        if (next.isEmpty()) sections.remove(key); else sections.put(key, next);
        revision++;
        touch(key);
    }

    public void removeChunk(int x, int z) {
        boolean changed=transitions.keySet().removeIf(key -> key.x == x && key.z == z);
        var iterator = sections.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().x == x && entry.getKey().z == z) {
                sources -= entry.getValue().size(); iterator.remove(); changed = true;
            }
        }
        contentVersions.keySet().removeIf(key -> key.x == x && key.z == z);
        if (changed) revision++;
    }

    public void clear() {
        boolean changed=!transitions.isEmpty() || !sections.isEmpty();
        transitions.clear();
        sections.clear(); sources=0;
        contentVersions.clear();
        linkedRecords=Map.of();cachedLinks=null;
        if(changed) revision++;
    }

    public Packed pack() {
        return pack(null);
    }

    public Packed pack(SectionRange range) {
        return pack(range, 0, false, false, false);
    }
    public Packed pack(SectionRange range, long now, boolean captureComplete) {
        return pack(range, now, captureComplete, true, false);
    }
    /** Immutable trajectories evaluated against the renderer's standard frame clock. */
    public Packed packTimeline(SectionRange range, long now, boolean captureComplete) {
        return pack(range, now, captureComplete, true, true);
    }
    /** Retire finite trajectories and invalidate the final cached mask exactly once. */
    public void advance(long now) {
        boolean changed = false;
        for (var iterator = transitions.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            var changes = entry.getValue();
            boolean retired = changes.values().removeIf(change -> change.finished(now));
            if (changes.isEmpty()) iterator.remove();
            if (retired) { touch(entry.getKey()); changed = true; }
        }
        if (changed) revision++;
    }
    record UploadSection(Section key, Short2IntOpenHashMap values, Map<Short, LightTransition> changes, int count,
                         Object contentVersion) {}
    java.util.List<UploadSection> select(SectionRange range, boolean interpolate) {
        var keys = new java.util.HashSet<>(sections.keySet());
        if (interpolate) keys.addAll(transitions.keySet());
        var selected = new java.util.ArrayList<UploadSection>();
        for (var key : keys) {
            if (range != null && !range.contains(key)) continue;
            var values = sections.get(key);
            var changes = interpolate ? transitions.get(key) : null;
            int count = values == null ? 0 : values.size();
            if (changes != null) for (short local : changes.keySet()) if (values == null || !values.containsKey(local)) count++;
            if (count == 0) continue;
            selected.add(new UploadSection(key,values,changes,count,contentVersions.get(key)));
        }
        return selected;
    }
    private Packed pack(SectionRange range, long now, boolean captureComplete, boolean interpolate, boolean timeline) {
        if (interpolate) advance(now);
        int stride = timeline ? TIMELINE_STRIDE : STRIDE;
        var selected = select(range,interpolate);
        int selectedSources=0;
        for(var entry:selected) selectedSources=Math.addExact(selectedSources,entry.count);
        int selectedSections = selected.size();
        int buckets = 2;
        while (buckets < selectedSections * 2L) buckets = Math.multiplyExact(buckets, 2);
        int words = Math.addExact(Math.addExact(HEADER_WORDS, Math.multiplyExact(buckets, 8)), Math.multiplyExact(selectedSources,stride));
        var records=SectionLightLinks.sourceRecords(selected.stream().map(UploadSection::key).toList(),HEADER_WORDS,buckets);
        if(cachedLinks==null || !records.equals(linkedRecords)) {
            cachedLinks=new SectionLightLinks(records);linkedRecords=records;
        }
        var links=cachedLinks;
        byte[] bytes = new byte[Math.multiplyExact(Math.addExact(words,links.words()), 4)];
        var output = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(0, timeline ? TIMELINE_MAGIC : MAGIC).putInt(4, buckets - 1).putInt(8, selectedSources).putInt(12, selectedSections);
        output.putInt(16, captureComplete ? 1 : 0);
        output.putInt(20,words).putInt(24,links.mask());
        int minX=Integer.MAX_VALUE,minY=minX,minZ=minX,maxX=Integer.MIN_VALUE,maxY=maxX,maxZ=maxX;
        for(var entry:selected) {
            var s=entry.key;
            minX=Math.min(minX,s.x);minY=Math.min(minY,s.y);minZ=Math.min(minZ,s.z);
            maxX=Math.max(maxX,s.x);maxY=Math.max(maxY,s.y);maxZ=Math.max(maxZ,s.z);
        }
        output.putInt(32,minX).putInt(36,minY).putInt(40,minZ).putInt(44,maxX).putInt(48,maxY).putInt(52,maxZ);
        int cursor = HEADER_WORDS + buckets * 8;
        for (var entry : selected) {
            var s = entry.key;
            int base = records.get(s)*4;
            output.putInt(base, s.x).putInt(base + 4, s.y).putInt(base + 8, s.z);
            output.putInt(base + 12, cursor).putInt(base + 16, entry.count);
            int maximum = 0;
            // Reuse the primitive entry cursor instead of allocating one wrapper per emitter.
            if (entry.values != null) for (var lights = Short2IntMaps.fastIterator(entry.values); lights.hasNext();) {
                var light = lights.next();
                int value = light.getIntValue(); short local = light.getShortKey();
                var change = entry.changes == null ? null : entry.changes.get(local);
                if(change==null) {
                    int level=value & 15;
                    maximum=Math.max(maximum,level);
                    writeStable(output,cursor,local,value);
                    if (timeline) output.putLong((cursor+6)*4, 0);
                } else if (timeline) {
                    maximum=Math.max(maximum,(int)Math.ceil(Math.max(change.from().level(),change.to().level())));
                    write(output,cursor,local,value,change.from());
                    output.putLong((cursor+6)*4,change.started());
                } else {
                    var sample=change.sample(now);
                    maximum=Math.max(maximum,(int)Math.ceil(sample.level()));
                    write(output,cursor,local,value,sample);
                }
                cursor += stride;
            }
            if (entry.changes != null) for (var change : entry.changes.entrySet()) {
                if (entry.values != null && entry.values.containsKey(change.getKey().shortValue())) continue;
                var transition = change.getValue();
                var sample = timeline ? transition.from() : transition.sample(now);
                maximum = Math.max(maximum,(int)Math.ceil(timeline ? Math.max(transition.from().level(),transition.to().level()) : sample.level()));
                write(output,cursor,change.getKey(),0,sample);
                if (timeline) output.putLong((cursor+6)*4,transition.started());
                cursor += stride;
            }
            output.putInt(base + 20, maximum);
        }
        links.write(output,words);
        return new Packed(bytes, selectedSources, selectedSections, revision);
    }
    private static void writeStable(ByteBuffer output,int cursor,short local,int value) {
        int rgb=value >>> 4;
        output.putInt(cursor++*4,Short.toUnsignedInt(local) | ((value&15)<<12));
        output.putInt(cursor++*4,rgb).putFloat(cursor++*4,value&15);
        output.putFloat(cursor++*4,((rgb>>>16)&255)/255f)
                .putFloat(cursor++*4,((rgb>>>8)&255)/255f).putFloat(cursor*4,(rgb&255)/255f);
    }
    private static void write(ByteBuffer output, int cursor, short local, int value, LightTransition.Sample sample) {
        output.putInt(cursor++ * 4, Short.toUnsignedInt(local) | ((value & 15) << 12));
        output.putInt(cursor++ * 4, value >>> 4);
        output.putFloat(cursor++ * 4, sample.level());
        output.putFloat(cursor++ * 4, sample.red()).putFloat(cursor++ * 4, sample.green()).putFloat(cursor * 4, sample.blue());
    }

    public static int hash(int x, int y, int z) {
        int value = x * 73856093 ^ y * 19349663 ^ z * 83492791;
        value ^= value >>> 16;
        return value;
    }
}
