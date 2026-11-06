package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;

/** Observe MC's committed meshes, rather than rebuilding an RT selection from raster draws. */
public final class CompiledTerrainStream {
    private record Entry(List<TerrainFrame.Section> sections, boolean complete) {}
    private static final IdentityHashMap<RenderSection, Entry> live = new IdentityHashMap<>();
    private static final IdentityHashMap<RenderSection, Boolean> owned = new IdentityHashMap<>();
    private static List<TerrainFrame.Section> snapshot = List.of();
    private static boolean dirty, complete = true;
    private CompiledTerrainStream() {}
    public static synchronized void own(RenderSection section) { owned.put(section, Boolean.TRUE); }
    public static synchronized void retire(RenderSection section) { owned.remove(section); released(section); }
    public static synchronized void clear() {
        owned.clear(); live.clear(); snapshot=List.of(); complete=true; dirty=false;
    }

    /** MC calls this after all layers of the new mesh have finished uploading. */
    public static synchronized void committed(RenderSection section, SectionMesh mesh) {
        if (!owned.containsKey(section)) return; // A late upload completion cannot resurrect a retired ViewArea.
        var sections = new ArrayList<TerrainFrame.Section>();
        boolean supported = true;
        if (mesh instanceof CompiledTerrain cpu) {
            supported = cpu.mcvulkanrt$complete();
            var origin = section.getRenderOrigin();
            for (var entry : cpu.mcvulkanrt$meshes().entrySet())
                sections.add(entry.getValue().section(origin.getX(), origin.getY(), origin.getZ(), 1));
        } else if (mesh.hasRenderableLayers()) supported = false;
        live.put(section, new Entry(List.copyOf(sections), supported));
        dirty = true;
    }
    /** Called before unload/reposition releases the old mesh. */
    public static synchronized void released(RenderSection section) {
        if (live.remove(section) != null) {
            dirty = true;
            if (live.isEmpty()) { snapshot=List.of();complete=true;dirty=false; }
        }
    }
    public static synchronized int trackedSections() { return live.size(); }
    public static synchronized TerrainFrame snapshot(long sequence) {
        if (dirty) {
            var sections = new ArrayList<TerrainFrame.Section>();
            complete = true;
            for (var entry : live.values()) {
                complete &= entry.complete;
                sections.addAll(entry.sections);
            }
            // Stable order matters to retained-scene providers, independent of map iteration order.
            sections.sort(java.util.Comparator.comparingInt(TerrainFrame.Section::x)
                    .thenComparingInt(TerrainFrame.Section::y).thenComparingInt(TerrainFrame.Section::z)
                    .thenComparingInt(s -> s.mesh().layer.ordinal()));
            snapshot = List.copyOf(sections);
            dirty = false;
        }
        return new TerrainFrame(sequence, complete, snapshot);
    }
}
