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
    static void beginSelection() { journal.beginSelection(); }
    /** Return the same complete capture used for this native slot's frame-local observation. */
    static java.util.List<TerrainFrame.Section> observe(RenderSection section, SectionMesh mesh) {
        var origin = section.getRenderOrigin();
        boolean supported = mesh instanceof CompiledTerrain cpu ? cpu.mcvulkanrt$complete() : !mesh.hasRenderableLayers();
        var meshes = mesh instanceof CompiledTerrain cpu ? cpu.mcvulkanrt$meshes() : java.util.Map.<net.minecraft.client.renderer.chunk.ChunkSectionLayer,TerrainMesh>of();
        var selected = journal.observe(section,origin.getX(),origin.getY(),origin.getZ(),meshes,supported);
        return supported ? selected : null;
    }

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
        var retained=journal.commit(section, sections, supported);
        if(retained!=null && mesh instanceof CompiledTerrain cpu) {
            // Both owners must point at the canonical capture. Retaining it only
            // in the journal would leave the freshly compiled identical arrays
            // pinned by our field on the new native SectionMesh as a second copy.
            boolean replaced=false;
            for(var value:retained)
                replaced|=cpu.mcvulkanrt$meshes().get(value.mesh().layer)!=value.mesh();
            if(replaced) {
                var captures=new java.util.EnumMap<net.minecraft.client.renderer.chunk.ChunkSectionLayer,TerrainMesh>(
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.class);
                for(var value:retained)captures.put(value.mesh().layer,value.mesh());
                cpu.mcvulkanrt$retainMeshes(captures);
            }
        }
    }
    /** Called before unload/reposition releases the old mesh. */
    public static void released(RenderSection section) { journal.release(section); }
    public static int trackedSections() { return journal.size(); }
    public record CaptureWork(long commits, long exactMeshReuses, long unchangedCommits) {}
    /** One immutable diagnostic sample; the capture path only advances primitive counters. */
    public static CaptureWork captureWork() {
        var work=journal.work();
        return new CaptureWork(work.commits(),work.exactMeshReuses(),work.unchangedCommits());
    }
    public static TerrainFrame snapshot(long sequence) { return journal.snapshot(sequence); }
}
