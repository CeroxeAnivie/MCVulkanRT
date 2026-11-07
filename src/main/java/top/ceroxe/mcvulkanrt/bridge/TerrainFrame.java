package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;

public record TerrainFrame(long sequence, boolean complete, List<Section> sections) {
    public TerrainFrame { sections = List.copyOf(sections); }
    public record Section(TerrainMesh mesh, int x, int y, int z, float visibility) {}
}
