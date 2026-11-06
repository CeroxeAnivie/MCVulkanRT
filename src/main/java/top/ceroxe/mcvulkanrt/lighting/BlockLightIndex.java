package top.ceroxe.mcvulkanrt.lighting;

import it.unimi.dsi.fastutil.shorts.Short2IntOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2IntMaps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import top.ceroxe.rt.renderer.api.SceneLight;

/** Sparse, client-owned native block emitters. No whitelist and no nearest-N truncation. */
public final class BlockLightIndex {
    public static final int MAGIC = 0x4d434c36, HEADER_WORDS = 16, STRIDE = 6;
    public static final int TIMELINE_MAGIC = 0x4d434c37, TIMELINE_STRIDE = 8;
    private final Map<Section, Short2IntOpenHashMap> sections = new HashMap<>();
    private final Map<Section, Map<Short, LightTransition>> transitions = new HashMap<>();
    private final Map<Section, Object> contentVersions = new HashMap<>();
    private final Map<Section, it.unimi.dsi.fastutil.shorts.Short2LongOpenHashMap> lightIds = new HashMap<>();
    private long nextLightId;
    private long revision;
    private int sources;
    private Map<Section,Integer> linkedRecords=Map.of();
    private SectionLightLinks cachedLinks;
    private record SceneSection(Object version, List<SceneLight> lights) {}
    private final Map<Section, SceneSection> sceneSections = new HashMap<>();
    private List<SceneLight> sceneSnapshot;
    private long sceneRevision = -1, sceneSectionBuilds, emitterShapeQueries;
    private SectionRange sceneRange;
    private record SparseSection(Object version,List<top.ceroxe.rt.renderer.api.SparseLightSource> sources) {}
    private final Map<Section,SparseSection> sparseSections=new HashMap<>();
    private List<top.ceroxe.rt.renderer.api.SparseLightSource> sparseSnapshot;
    private java.util.Set<SparseSection> sparseSelection=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private long sparseRevision=-1;
    private SectionRange sparseRange;
    /** One source per native emitter, preserving shape, RGB max composition and live transitions. */
    public List<top.ceroxe.rt.renderer.api.SparseLightSource> sparseSources(SectionRange range,long now,EmitterBounds bounds) {
        advance(now);
        if(sparseSnapshot!=null&&sparseRevision==revision&&java.util.Objects.equals(sparseRange,range)&&!transitioning()) return sparseSnapshot;
        var selection=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<SparseSection,Boolean>());
        var orderedSelection=new java.util.ArrayList<SparseSection>();
        int sourceCount=0;
        for(var section:select(range,true)) {
            var cached=sparseSections.get(section.key);
            if(cached==null||cached.version!=section.contentVersion||section.changes!=null&&!section.changes.isEmpty()) {
                var sources=new java.util.ArrayList<top.ceroxe.rt.renderer.api.SparseLightSource>();
                var keys=new it.unimi.dsi.fastutil.shorts.ShortOpenHashSet();
                if(section.values!=null)keys.addAll(section.values.keySet());
                if(section.changes!=null)keys.addAll(section.changes.keySet());
                for(short key:keys) {
                    int value=section.values==null?0:section.values.get(key);
                    var transition=section.changes==null?null:section.changes.get(key);
                    var sample=transition==null?LightTransition.Sample.of(value&15,value>>>4):transition.sample(now);
                    if(sample.level()<=0)continue;
                    int x=section.key.x*16+(key&15),y=section.key.y*16+((key>>>4)&15),z=section.key.z*16+((key>>>8)&15);
                    var ids=lightIds.computeIfAbsent(section.key,ignored->new it.unimi.dsi.fastutil.shorts.Short2LongOpenHashMap());
                    if(!ids.containsKey(key)){if(nextLightId>=(1L<<62)-6)throw new IllegalStateException("Block source identity space exhausted");ids.put(key,nextLightId);nextLightId+=6;}
                    var box=bounds.at(x,y,z);
                    sources.add(new top.ceroxe.rt.renderer.api.SparseLightSource(ids.get(key),
                            top.ceroxe.rt.renderer.api.SparseLightSource.Shape.BOX,
                            x+(box.minX+box.maxX)*.5,y+(box.minY+box.maxY)*.5,z+(box.minZ+box.maxZ)*.5,
                            (float)(box.maxX-box.minX)*.5f,(float)(box.maxY-box.minY)*.5f,(float)(box.maxZ-box.minZ)*.5f,
                            0,-1,0,sample.red(),sample.green(),sample.blue(),sample.level()/15,Math.max(.001f,sample.level()),1,1,-1,
                            top.ceroxe.rt.renderer.api.SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                            top.ceroxe.rt.renderer.api.SparseLightSource.Layer.STATIC,
                            top.ceroxe.rt.renderer.api.SparseLightSource.Attenuation.MANHATTAN_LINEAR)
                            .withVisibility(top.ceroxe.rt.renderer.api.SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1));
                }
                cached=new SparseSection(section.contentVersion,List.copyOf(sources));sparseSections.put(section.key,cached);
            }
            selection.add(cached);orderedSelection.add(cached);sourceCount+=cached.sources.size();
        }
        sparseSections.keySet().removeIf(key->!contentVersions.containsKey(key));
        sparseRevision=revision;sparseRange=range;
        // Range/world changes outside this receiver set do not change its immutable sources.
        // Preserve identity so the publisher also avoids rebuilding/comparing its complete map.
        if(sparseSnapshot!=null&&selection.size()==sparseSelection.size()&&sparseSelection.containsAll(selection))return sparseSnapshot;
        sparseSelection=selection;
        var result=new java.util.ArrayList<top.ceroxe.rt.renderer.api.SparseLightSource>(sourceCount);
        for(var section:orderedSelection)result.addAll(section.sources);
        return sparseSnapshot=List.copyOf(result);
    }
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
    @FunctionalInterface public interface EmitterBounds {
        net.minecraft.world.phys.AABB at(int x, int y, int z);
    }
    public long sceneSectionBuilds() { return sceneSectionBuilds; }
    public long emitterShapeQueries() { return emitterShapeQueries; }
    /** Same immutable list until a source, shape, range or active transition actually changes. */
    public List<SceneLight> sceneLights(SectionRange range, long now, EmitterBounds bounds) {
        advance(now);
        if (sceneSnapshot != null && sceneRevision == revision && java.util.Objects.equals(sceneRange, range)
                && !transitioning()) return sceneSnapshot;
        var result = new java.util.ArrayList<SceneLight>();
        for (var section : select(range, true)) {
            var cached = sceneSections.get(section.key);
            boolean animated = section.changes != null && !section.changes.isEmpty();
            if (cached == null || cached.version != section.contentVersion || animated) {
                var lights = buildSceneSection(section, now, bounds);
                cached = new SceneSection(section.contentVersion, lights);
                sceneSections.put(section.key, cached);
                sceneSectionBuilds++;
            }
            result.addAll(cached.lights);
        }
        var snapshot = List.copyOf(result);
        if (!transitioning()) {
            sceneSnapshot = snapshot;
            sceneRevision = revision;
            sceneRange = range;
        }
        return snapshot;
    }
    /** Six face samples retain the existing shape, power, shadow and stable-ID semantics. */
    private List<SceneLight> buildSceneSection(UploadSection section, long now, EmitterBounds bounds) {
        var result = new java.util.ArrayList<SceneLight>(section.count * 6);
            var keys = new it.unimi.dsi.fastutil.shorts.ShortOpenHashSet();
            if (section.values != null) keys.addAll(section.values.keySet());
            if (section.changes != null) for (short key : section.changes.keySet()) keys.add(key);
            for (short key : keys) {
                int value = section.values == null ? 0 : section.values.get(key);
                var transition = section.changes == null ? null : section.changes.get(key);
                var sample = transition == null ? LightTransition.Sample.of(value & 15, value >>> 4) : transition.sample(now);
                if (sample.level() <= 0) continue;
                int x = section.key.x * 16 + (key & 15), y = section.key.y * 16 + ((key >>> 4) & 15),
                        z = section.key.z * 16 + ((key >>> 8) & 15);
                var ids = lightIds.computeIfAbsent(section.key, ignored -> new it.unimi.dsi.fastutil.shorts.Short2LongOpenHashMap());
                if (!ids.containsKey(key)) {
                    if (nextLightId >= (1L << 62) - 6) throw new IllegalStateException("Block light identity space exhausted");
                    ids.put(key, nextLightId); nextLightId += 6;
                }
                long id = ids.get(key);
                var box = bounds.at(x, y, z);
                emitterShapeQueries++;
                double[] center = {(box.minX + box.maxX) * .5, (box.minY + box.maxY) * .5, (box.minZ + box.maxZ) * .5};
                double[] low = {box.minX, box.minY, box.minZ}, high = {box.maxX, box.maxY, box.maxZ};
                double[] area = {(box.maxY-box.minY)*(box.maxZ-box.minZ), (box.maxX-box.minX)*(box.maxZ-box.minZ), (box.maxX-box.minX)*(box.maxY-box.minY)};
                double totalArea = 2 * (area[0] + area[1] + area[2]);
                for (int face = 0; face < 6; face++) {
                    int axis = face / 2;
                    if (area[axis] <= 0) continue;
                    double[] point = center.clone();
                    point[axis] = (face % 2 == 0 ? low[axis] - 1.0/64 : high[axis] + 1.0/64);
                    result.add(SceneLight.point(id + face, x + point[0], y + point[1], z + point[2])
                            .color(sample.red(), sample.green(), sample.blue())
                            .intensity((float)(sample.level() * sample.level() * .12 * area[axis] / totalArea))
                            .range(Math.max(1, sample.level())).build());
                }
            }
        return List.copyOf(result);
    }
    /** Vanilla connected shapes can depend on the changed block and its immediate neighbors. */
    public void shapeChanged(int x, int y, int z) {
        boolean changed = false;
        for (int sx = (x - 1) >> 4; sx <= (x + 1) >> 4; sx++)
            for (int sy = (y - 1) >> 4; sy <= (y + 1) >> 4; sy++)
                for (int sz = (z - 1) >> 4; sz <= (z + 1) >> 4; sz++) {
                    var key = new Section(sx, sy, sz);
                    if (!sections.containsKey(key) && !transitions.containsKey(key)) continue;
                    touch(key); changed = true;
                }
        if (changed) revision++;
    }
    /** Chunk publication/removal can change connected shapes across its border. */
    public void neighboringChunkChanged(int x, int z) {
        boolean changed = false;
        for (var key : List.copyOf(contentVersions.keySet())) {
            if (Math.abs((long)key.x - x) > 1 || Math.abs((long)key.z - z) > 1) continue;
            touch(key); changed = true;
        }
        if (changed) revision++;
    }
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
        var key = new Section(x >> 4, y >> 4, z >> 4);
        if (!sections.containsKey(key) && !transitions.containsKey(key)) lightIds.remove(key);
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
        sceneSections.remove(key);
        sceneSnapshot = null;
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
        if (next.isEmpty()) lightIds.remove(key);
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
        lightIds.keySet().removeIf(key -> key.x == x && key.z == z);
        sceneSections.keySet().removeIf(key -> key.x == x && key.z == z);
        sceneSnapshot = null;
        sparseSections.keySet().removeIf(key -> key.x == x && key.z == z);
        // Revision/section identities decide whether the receiver set changed.
        // Unrelated unloads must not force the publisher to compare every source again.
        if (changed) revision++;
    }

    public void clear() {
        boolean changed=!transitions.isEmpty() || !sections.isEmpty();
        transitions.clear();
        sections.clear(); sources=0;
        contentVersions.clear();
        lightIds.clear();
        sceneSections.clear(); sceneSnapshot=null; sceneRange=null; sceneRevision=-1;
        sparseSections.clear(); sparseSnapshot=null; sparseSelection.clear(); sparseRange=null; sparseRevision=-1;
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
            if (changes.isEmpty() && !sections.containsKey(entry.getKey())) lightIds.remove(entry.getKey());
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
