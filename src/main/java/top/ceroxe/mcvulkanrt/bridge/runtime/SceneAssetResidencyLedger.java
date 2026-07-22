package top.ceroxe.mcvulkanrt.bridge.runtime;

import java.util.HashSet;
import java.util.Set;
import java.util.Objects;

/** Tracks only asset identities accepted by the renderer, never merely observed worker facts. */
public final class SceneAssetResidencyLedger {
    private final Set<Long> textures = new HashSet<>();
    private final Set<Long> materials = new HashSet<>();
    private final Set<Long> meshes = new HashSet<>();
    private final Set<Long> instances = new HashSet<>();
    private final Set<Long> lights = new HashSet<>();

    public synchronized void accept(SceneDelta accepted) {
        Objects.requireNonNull(accepted, "accepted");
        if (accepted.reset()) {
            clear();
        }
        accepted.upserts().textures().forEach(value -> textures.add(value.id()));
        accepted.upserts().materials().forEach(value -> materials.add(value.id()));
        accepted.upserts().meshes().forEach(value -> meshes.add(value.id()));
        accepted.upserts().instances().forEach(value -> instances.add(value.id()));
        accepted.upserts().lights().forEach(value -> lights.add(value.id()));
        remove(accepted.removals().textureIds(), textures);
        remove(accepted.removals().materialIds(), materials);
        remove(accepted.removals().meshIds(), meshes);
        remove(accepted.removals().instanceIds(), instances);
        remove(accepted.removals().lightIds(), lights);
    }

    public synchronized boolean textureResident(long id) { return textures.contains(id); }
    public synchronized boolean materialResident(long id) { return materials.contains(id); }
    public synchronized boolean meshResident(long id) { return meshes.contains(id); }
    public synchronized boolean instanceResident(long id) { return instances.contains(id); }
    public synchronized boolean lightResident(long id) { return lights.contains(id); }

    public synchronized void clear() {
        textures.clear();
        materials.clear();
        meshes.clear();
        instances.clear();
        lights.clear();
    }

    private static void remove(java.nio.LongBuffer ids, Set<Long> target) {
        while (ids.hasRemaining()) {
            target.remove(ids.get());
        }
    }
}
