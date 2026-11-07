package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;

public record TerrainFrame(long sequence, boolean complete, List<Section> sections, Delta delta, List<Section> receivers) {
    public TerrainFrame(long sequence, boolean complete, List<Section> sections) {
        this(sequence, complete, sections, null, sections);
    }
    public TerrainFrame(long sequence, boolean complete, List<Section> sections, Delta delta) {
        this(sequence, complete, sections, delta, sections);
    }
    public TerrainFrame { sections = List.copyOf(sections); receivers = List.copyOf(receivers); }
    /** Geometry residency and this frame's native raster receivers have independent lifetimes. */
    public TerrainFrame withReceivers(List<Section> selected, boolean selectionComplete) {
        return new TerrainFrame(sequence, complete && selectionComplete, sections, delta, selected);
    }
    /** Net native commits since one exact immutable snapshot; missed snapshots require a full resync. */
    public record Delta(List<Section> base, List<Section> upserts, List<Section> removals) {
        public Delta {
            java.util.Objects.requireNonNull(base);
            upserts = List.copyOf(upserts); removals = List.copyOf(removals);
        }
    }
    public record Section(TerrainMesh mesh, int x, int y, int z, float visibility) {}
}
