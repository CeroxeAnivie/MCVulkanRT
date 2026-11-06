package top.ceroxe.mcvulkanrt.renderer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import top.ceroxe.rt.renderer.api.SceneLight;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** Static MC snapshots retain identity; moving lights remain exact per-frame inputs. */
final class SceneLightPublisher {
    private final Map<Long, SceneLight> blocks = new HashMap<>(), dynamic = new HashMap<>();
    private List<SceneLight> previousBlocks;

    boolean synchronize(SceneTransaction.Builder transaction, List<SceneLight> blockLights, List<SceneLight> movingLights) {
        boolean changed = false;
        if (blockLights != previousBlocks) {
            changed = update(transaction, blocks, blockLights);
            previousBlocks = blockLights;
        }
        return update(transaction, dynamic, movingLights) | changed;
    }
    private static boolean update(SceneTransaction.Builder transaction, Map<Long, SceneLight> previous, List<SceneLight> lights) {
        var next = new HashMap<Long, SceneLight>(lights.size());
        boolean changed = false;
        for (var light : lights) {
            if (next.put(light.id(), light) != null) throw new IllegalArgumentException("Duplicate MC light identity " + light.id());
            if (!light.equals(previous.get(light.id()))) { transaction.upsert(light); changed = true; }
        }
        for (long id : previous.keySet()) if (!next.containsKey(id)) { transaction.removeLight(id); changed = true; }
        previous.clear(); previous.putAll(next);
        return changed;
    }
    void clear() { blocks.clear(); dynamic.clear(); previousBlocks = null; }
}
