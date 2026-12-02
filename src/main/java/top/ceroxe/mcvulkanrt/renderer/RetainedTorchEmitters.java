package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TorchFlameEmission;
import top.ceroxe.rt.renderer.api.OpticalTriangleEmitter;

/** Only torch-bearing section layers own batches; unchanged frames reuse the same flat snapshot. */
final class RetainedTorchEmitters {
    private static final class Batch {
        final List<TorchEmitterGeometry.Face> faces;
        List<OpticalTriangleEmitter> emitters;

        Batch(List<TorchEmitterGeometry.Face> faces) { this.faces = faces; }
    }

    private final Map<TerrainFrame.Location, Batch> batches = new LinkedHashMap<>();
    private List<TorchFlameEmission.Patch> patches = List.of();
    private List<OpticalTriangleEmitter> snapshot = List.of();
    private boolean dirty;

    void replace(TerrainFrame.Section section, AtlasReader atlas) {
        var faces = TorchEmitterGeometry.capture(section.mesh(), atlas);
        if (faces.isEmpty()) {
            remove(section.location());
        } else {
            batches.put(section.location(), new Batch(faces));
            dirty = true;
        }
    }

    boolean remove(TerrainFrame.Location location) {
        if (batches.remove(location) == null) return false;
        dirty = true;
        return true;
    }

    List<OpticalTriangleEmitter> snapshot(AtlasReader atlas) {
        var nextPatches = atlas != null && !batches.isEmpty() ? atlas.torchPatches() : List.<TorchFlameEmission.Patch>of();
        boolean recolor = nextPatches != patches;
        if (!dirty && !recolor) return snapshot;
        var next = new ArrayList<OpticalTriangleEmitter>();
        for (var entry : batches.entrySet()) {
            var batch = entry.getValue();
            if (recolor || batch.emitters == null) batch.emitters = TorchEmitterGeometry.emit(batch.faces, nextPatches, entry.getKey());
            next.addAll(batch.emitters);
        }
        if (!next.equals(snapshot)) snapshot = List.copyOf(next);
        patches = nextPatches;
        dirty = false;
        return snapshot;
    }

    void reset() {
        batches.clear();
        patches = List.of();
        snapshot = List.of();
        dirty = false;
    }
}
