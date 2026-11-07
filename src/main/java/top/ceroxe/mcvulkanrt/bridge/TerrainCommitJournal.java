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
    private List<TerrainFrame.Section> snapshot = List.of();
    private TerrainFrame.Delta delta;
    private boolean complete = true;

    synchronized void own(Object slot) { owned.put(slot, Boolean.TRUE); }
    synchronized void retire(Object slot) { owned.remove(slot); release(slot); }
    synchronized void clear() {
        owned.clear(); live.clear(); pending.clear(); snapshot=List.of(); delta=null; complete=true;
    }
    synchronized void commit(Object slot, List<TerrainFrame.Section> sections, boolean supported) {
        if (!owned.containsKey(slot)) return; // Late completion cannot resurrect a retired ViewArea.
        var current = new Entry(List.copyOf(sections), supported);
        Entry previous = live.get(slot);
        if (current.equals(previous)) return;
        live.put(slot, current);
        pending.putIfAbsent(slot, previous == null ? EMPTY : previous);
    }
    synchronized void release(Object slot) {
        Entry previous = live.remove(slot);
        if (previous != null) pending.putIfAbsent(slot, previous);
    }
    synchronized int size() { return live.size(); }
    synchronized TerrainFrame snapshot(long sequence) {
        if (!pending.isEmpty()) {
            var upserts = new ArrayList<TerrainFrame.Section>();
            var removals = new ArrayList<TerrainFrame.Section>();
            boolean changed = false;
            for (var item : pending.entrySet()) {
                Entry current = live.getOrDefault(item.getKey(), EMPTY);
                if (current.equals(item.getValue())) continue;
                changed = true;
                removals.addAll(item.getValue().sections);
                upserts.addAll(current.sections);
            }
            pending.clear();
            if (changed) {
                delta = new TerrainFrame.Delta(snapshot, upserts, removals);
                var sections = new ArrayList<TerrainFrame.Section>();
                complete = true;
                for (var entry : live.values()) {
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
