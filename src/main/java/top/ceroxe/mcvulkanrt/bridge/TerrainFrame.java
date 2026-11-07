package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;

public record TerrainFrame(long sequence, boolean complete, List<Section> sections, Delta delta) {
    public TerrainFrame(long sequence, boolean complete, List<Section> sections) {
        this(sequence, complete, sections, null);
    }
    public TerrainFrame { sections = List.copyOf(sections); }
    /** Net native commits since one exact immutable snapshot; missed snapshots require a full resync. */
    public record Delta(List<Section> base, List<Section> upserts, List<Section> removals) {
        public Delta {
            java.util.Objects.requireNonNull(base);
            upserts = List.copyOf(upserts); removals = List.copyOf(removals);
        }
    }
    public record Section(TerrainMesh mesh, int x, int y, int z, float visibility) {}
}
