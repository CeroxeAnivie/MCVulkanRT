package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;

/** Capture MC's committed meshes, including off-screen shadow contributors. */
public final class CompiledTerrainStream {
    private static final TerrainCommitJournal journal = new TerrainCommitJournal();
    private CompiledTerrainStream() {}
    public static void own(RenderSection section) { journal.own(section); }
    public static void retire(RenderSection section) { journal.retire(section); }
    public static void clear() { journal.clear(); }

    /** MC calls this after all layers of the new mesh have finished uploading. */
    public static void committed(RenderSection section, SectionMesh mesh) {
        var sections = new ArrayList<TerrainFrame.Section>();
        boolean supported = true;
        if (mesh instanceof CompiledTerrain cpu) {
            supported = cpu.mcvulkanrt$complete();
            var origin = section.getRenderOrigin();
            for (var entry : cpu.mcvulkanrt$meshes().entrySet())
                sections.add(entry.getValue().section(origin.getX(), origin.getY(), origin.getZ(), 1));
        } else if (mesh.hasRenderableLayers()) supported = false;
        journal.commit(section, sections, supported);
    }
    /** Called before unload/reposition releases the old mesh. */
    public static void released(RenderSection section) { journal.release(section); }
    public static int trackedSections() { return journal.size(); }
    public static TerrainFrame snapshot(long sequence) { return journal.snapshot(sequence); }
}
