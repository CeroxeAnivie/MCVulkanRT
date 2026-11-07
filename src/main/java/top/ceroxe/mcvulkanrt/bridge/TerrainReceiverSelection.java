package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;

/** Render-thread copy of MC's actual selected layers and their native fade. Never owns residency. */
final class TerrainReceiverSelection {
    private final ArrayList<TerrainFrame.Section> selected = new ArrayList<>();
    private List<TerrainFrame.Section> published = List.of();
    private int candidateStart;
    private boolean complete = true;
    private int missingCaptures, rasterMismatches;
    void begin() { selected.clear(); candidateStart = 0; complete = true; missingCaptures = rasterMismatches = 0; }
    void beginSection() { candidateStart = selected.size(); }
    void add(TerrainFrame.Section section) { selected.add(section); }
    void add(TerrainFrame.Section section, int rasterIndexCount) {
        if (section == null) { missingCaptures++; incomplete(); return; }
        if (section.mesh().rasterIndexCount() != rasterIndexCount) { rasterMismatches++; incomplete(); return; }
        selected.add(section);
    }
    int missingCaptures() { return missingCaptures; }
    int rasterMismatches() { return rasterMismatches; }
    void incomplete() { complete = false; }
    void visibility(float value) {
        if (!Float.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("Invalid native terrain fade");
        if (value == 1f) return;
        for (int i = candidateStart; i < selected.size(); i++) {
            var section = selected.get(i);
            selected.set(i, section.mesh().section(section.x(), section.y(), section.z(), value));
        }
    }
    TerrainFrame apply(TerrainFrame resident) {
        if (!selected.equals(published)) published = List.copyOf(selected);
        return resident.withReceivers(published, complete);
    }
    void clear() { begin(); published = List.of(); }
}
