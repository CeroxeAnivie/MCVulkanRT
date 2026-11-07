package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** MC owns each slot; retain only its committed facts and the first old value of this batch. */
final class TerrainCommitJournal {
    private record Entry(List<TerrainFrame.Section> sections, boolean complete) {}
    private static final Entry EMPTY = new Entry(List.of(), true);
    private final IdentityHashMap<Object, Entry> live = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> owned = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Entry> pending = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Entry> published = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Entry> observed = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> previousObserved = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> candidates = new IdentityHashMap<>();
    private List<TerrainFrame.Section> snapshot = List.of();
    private TerrainFrame.Delta delta;
    private boolean complete = true;
    private long commits, exactMeshReuses, unchangedCommits;

    record Work(long commits, long exactMeshReuses, long unchangedCommits) {}
    synchronized Work work() { return new Work(commits, exactMeshReuses, unchangedCommits); }

    synchronized void own(Object slot) { owned.put(slot, Boolean.TRUE); }
    synchronized void retire(Object slot) { owned.remove(slot); observed.remove(slot); release(slot); }
    synchronized void clear() {
        owned.clear(); live.clear(); pending.clear(); snapshot=List.of(); delta=null; complete=true;
        published.clear(); observed.clear(); previousObserved.clear(); candidates.clear();
        commits=exactMeshReuses=unchangedCommits=0;
    }
    synchronized List<TerrainFrame.Section> commit(Object slot, List<TerrainFrame.Section> sections, boolean supported) {
        if (!owned.containsKey(slot)) return null; // Late completion cannot resurrect a retired ViewArea.
        Entry previous = live.get(slot);
        Entry beforeBatch = pending.get(slot);
        commits++;
        if(previous!=null && previous.complete==supported && previous.sections.equals(sections)) {
            unchangedCommits++;return previous.sections;
        }
        // The previous committed meshes are still strongly owned here. Deduplicate before
        // replacing that ownership, not later through the renderer's weak source reference.
        // This avoids publishing a new terrain snapshot, atlas mapping and API transaction
        // for an exact recompilation. Lightmap, tint, UV, normals and every real edit remain
        // part of sameContent; this is never a geometry-only or approximate comparison.
        var canonical = new ArrayList<TerrainFrame.Section>(sections.size());
        for (var section : sections) {
            var retained=section;
            if (previous != null) for (var old : previous.sections) {
                if (old.x()==section.x() && old.y()==section.y() && old.z()==section.z()
                        && Float.compare(old.visibility(),section.visibility())==0
                        && section.mesh().sameContent(old.mesh())) {
                    retained=old;
                    if (old.mesh()!=section.mesh()) exactMeshReuses++;
                    break;
                }
            }
            // Replacing a native SectionMesh can release its old slot first.
            // The journal still owns that first old capture until publication;
            // an exact restore must not lose its identity at this boundary.
            if(retained==section && beforeBatch!=null) for(var old:beforeBatch.sections) {
                if(old.x()==section.x() && old.y()==section.y() && old.z()==section.z()
                        && Float.compare(old.visibility(),section.visibility())==0
                        && section.mesh().sameContent(old.mesh())) {
                    retained=old;
                    if(old.mesh()!=section.mesh())exactMeshReuses++;
                    break;
                }
            }
            canonical.add(retained);
        }
        List<TerrainFrame.Section> committed=List.copyOf(canonical);
        // Layer iteration order is not a scene change. Keep the old immutable order
        // when all exact section facts survived, even if the native map reordered.
        if(previous!=null && committed.size()==previous.sections.size()
                && committed.containsAll(previous.sections)) committed=previous.sections;
        else if(beforeBatch!=null && committed.size()==beforeBatch.sections.size()
                && committed.containsAll(beforeBatch.sections)) committed=beforeBatch.sections;
        var current = new Entry(committed, supported);
        if (current.equals(previous)) { unchangedCommits++; return previous.sections; }
        live.put(slot, current);
        pending.putIfAbsent(slot, previous == null ? EMPTY : previous);
        return current.sections;
    }
    synchronized void release(Object slot) {
        Entry previous = live.remove(slot);
        if (previous != null) pending.putIfAbsent(slot, previous);
    }
    synchronized int size() { return live.size(); }
    synchronized void beginSelection() { observed.clear(); }
    /** Freeze the actual native mesh read for this slot, including empty and secondary-only layers.
     * Empty CompileTask publication can swap the native mesh before acquiring MC's copy lock.
     * Therefore the render selection, not that lock alone, pairs the current frame's facts. */
    synchronized List<TerrainFrame.Section> observe(Object slot, int x, int y, int z,
            java.util.Map<?,TerrainMesh> meshes, boolean supported) {
        if (!owned.containsKey(slot)) return null;
        Entry entry = matching(live.get(slot),x,y,z,meshes,supported);
        if (entry == null) entry = matching(published.get(slot),x,y,z,meshes,supported);
        if (entry == null) {
            var sections = new ArrayList<TerrainFrame.Section>(meshes.size());
            for (var mesh : meshes.values()) sections.add(mesh.section(x,y,z,1));
            entry = new Entry(List.copyOf(sections),supported);
        }
        observed.put(slot,entry);
        return entry.sections;
    }
    private static Entry matching(Entry entry,int x,int y,int z,java.util.Map<?,TerrainMesh> meshes,boolean supported) {
        if (entry == null || entry.complete != supported || entry.sections.size() != meshes.size()) return null;
        for (var section : entry.sections)
            if (section.x()!=x || section.y()!=y || section.z()!=z || meshes.get(section.mesh().layer)!=section.mesh()) return null;
        return entry;
    }
    synchronized TerrainFrame snapshot(long sequence) {
        if (!pending.isEmpty() || !observed.isEmpty() || !previousObserved.isEmpty()) {
            candidates.clear();
            for (var slot : pending.keySet()) candidates.put(slot,Boolean.TRUE);
            for (var slot : observed.keySet()) candidates.put(slot,Boolean.TRUE);
            for (var slot : previousObserved.keySet()) candidates.put(slot,Boolean.TRUE);
            var upserts = new ArrayList<TerrainFrame.Section>();
            var removals = new ArrayList<TerrainFrame.Section>();
            boolean changed = false;
            for (var slot : candidates.keySet()) {
                Entry current = owned.containsKey(slot) ? observed.getOrDefault(slot,live.getOrDefault(slot,EMPTY)) : EMPTY;
                Entry before = published.getOrDefault(slot,EMPTY);
                if (current.equals(before)) continue;
                changed = true;
                // Canonical unchanged layers remain owned by the same native slot.
                // Do not remove and re-add their tile references or visit them in
                // scene synchronization just because another layer recompiled.
                for(var old:before.sections)
                    if(!current.sections.contains(old)) removals.add(old);
                for(var next:current.sections)
                    if(!before.sections.contains(next)) upserts.add(next);
                if (current.equals(EMPTY)) published.remove(slot); else published.put(slot,current);
            }
            pending.clear();
            previousObserved.clear();
            for (var slot : observed.keySet()) previousObserved.put(slot,Boolean.TRUE);
            observed.clear(); candidates.clear();
            if (changed) {
                delta = new TerrainFrame.Delta(snapshot, upserts, removals);
                var sections = new ArrayList<TerrainFrame.Section>();
                complete = true;
                for (var entry : published.values()) {
                    complete &= entry.complete;
                    sections.addAll(entry.sections);
                }
                // Stable API identity comes from mesh/location IDs, never iteration order.
                snapshot = List.copyOf(sections);
            }
        }
        return new TerrainFrame(sequence, complete, snapshot, delta);
    }
}
