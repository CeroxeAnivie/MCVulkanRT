package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;
import top.ceroxe.mcvulkanrt.renderer.api.SceneLight;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Single-writer coalescer for Minecraft observations.
 *
 * <p>Hooks frequently report the same section or entity more than once in one frame, and a
 * removal can race a replacement while asynchronous compilation is being cancelled. This owner
 * collapses those observations before the renderer sees them: last upsert wins, a later upsert
 * cancels a pending removal, and a later removal cancels a pending upsert. Values are sorted by
 * stable identity before publication so JFR captures and replay artifacts are deterministic.</p>
 */
public final class SceneDeltaAccumulator {
    private final Map<Long, TextureAsset> textures = new HashMap<>();
    private final Map<Long, MaterialAsset> materials = new HashMap<>();
    private final Map<Long, MeshAsset> meshes = new HashMap<>();
    private final Map<Long, SceneInstance> instances = new HashMap<>();
    private final Map<Long, SceneLight> lights = new HashMap<>();
    private final Set<Long> removedTextures = new HashSet<>();
    private final Set<Long> removedMaterials = new HashSet<>();
    private final Set<Long> removedMeshes = new HashSet<>();
    private final Set<Long> removedInstances = new HashSet<>();
    private final Set<Long> removedLights = new HashSet<>();
    private boolean reset;
    /* Generation zero is reserved for the never-mutated state; every snapshot is valid. */
    private long mutationGeneration = 1L;
    private long resetGeneration;

    public synchronized void reset() {
        clearPending();
        reset = true;
        mutationGeneration = nextGeneration(mutationGeneration);
        resetGeneration = mutationGeneration;
    }

    /** Merges one immutable worker batch without assigning a renderer revision. */
    public synchronized void merge(SceneDelta delta) {
        merge(delta, null);
    }

    /**
     * Merges against accepted renderer residency. A removal of an identity that exists only as a
     * pending upsert cancels that upsert without emitting an invalid backend removal.
     */
    public synchronized void merge(SceneDelta delta, SceneAssetResidencyLedger residency) {
        Objects.requireNonNull(delta, "delta");
        if (delta.reset()) {
            reset();
        }
        delta.upserts().textures().forEach(value -> upsert(value, textures, removedTextures));
        delta.upserts().materials().forEach(value -> upsert(value, materials, removedMaterials));
        delta.upserts().meshes().forEach(value -> upsert(value, meshes, removedMeshes));
        delta.upserts().instances().forEach(value -> upsert(value, instances, removedInstances));
        delta.upserts().lights().forEach(value -> upsert(value, lights, removedLights));
        mergeRemovals(delta.removals().textureIds(), textures, removedTextures,
                id -> residency == null || (!reset && residency.textureResident(id)));
        mergeRemovals(delta.removals().materialIds(), materials, removedMaterials,
                id -> residency == null || (!reset && residency.materialResident(id)));
        mergeRemovals(delta.removals().meshIds(), meshes, removedMeshes,
                id -> residency == null || (!reset && residency.meshResident(id)));
        mergeRemovals(delta.removals().instanceIds(), instances, removedInstances,
                id -> residency == null || (!reset && residency.instanceResident(id)));
        mergeRemovals(delta.removals().lightIds(), lights, removedLights,
                id -> residency == null || (!reset && residency.lightResident(id)));
        mutationGeneration = nextGeneration(mutationGeneration);
    }

    public synchronized void upsert(TextureAsset value) { upsert(value, textures, removedTextures); }
    public synchronized void upsert(MaterialAsset value) { upsert(value, materials, removedMaterials); }
    public synchronized void upsert(MeshAsset value) { upsert(value, meshes, removedMeshes); }
    public synchronized void upsert(SceneInstance value) { upsert(value, instances, removedInstances); }
    public synchronized void upsert(SceneLight value) { upsert(value, lights, removedLights); }

    public synchronized void removeTexture(long id) { remove(id, textures, removedTextures); }
    public synchronized void removeMaterial(long id) { remove(id, materials, removedMaterials); }
    public synchronized void removeMesh(long id) { remove(id, meshes, removedMeshes); }
    public synchronized void removeInstance(long id) { remove(id, instances, removedInstances); }
    public synchronized void removeLight(long id) { remove(id, lights, removedLights); }

    /** Returns an immutable view of pending facts without consuming them. */
    public synchronized SceneDelta snapshot() {
        return buildDelta();
    }

    public synchronized PendingBatch snapshotPending() {
        return new PendingBatch(buildDelta(), mutationGeneration, resetGeneration);
    }

    /** Acknowledges a previously snapshotted batch after renderer acceptance. */
    public synchronized void acknowledge(SceneDelta published) {
        Objects.requireNonNull(published, "published");
        acknowledge(new PendingBatch(published, mutationGeneration, resetGeneration));
    }

    /**
     * Selectively retires the values represented by an accepted batch. Values written after the
     * snapshot remain pending, which is what allows asynchronous section workers to publish while
     * the render thread is submitting the previous generation.
     */
    public synchronized void acknowledge(PendingBatch published) {
        Objects.requireNonNull(published, "published");
        SceneDelta delta = published.delta();
        if (delta.reset() && reset && resetGeneration == published.resetGeneration()) {
            reset = false;
        }
        removePublished(delta.upserts().textures(), textures);
        removePublished(delta.upserts().materials(), materials);
        removePublished(delta.upserts().meshes(), meshes);
        removePublished(delta.upserts().instances(), instances);
        removePublished(delta.upserts().lights(), lights);
        removePublishedRemovals(delta.removals().textureIds(), textures, removedTextures);
        removePublishedRemovals(delta.removals().materialIds(), materials, removedMaterials);
        removePublishedRemovals(delta.removals().meshIds(), meshes, removedMeshes);
        removePublishedRemovals(delta.removals().instanceIds(), instances, removedInstances);
        removePublishedRemovals(delta.removals().lightIds(), lights, removedLights);
        mutationGeneration = nextGeneration(mutationGeneration);
    }

    /** Legacy convenience for isolated callers that do not need retry semantics. */
    public synchronized SceneDelta drain() {
        SceneDelta result = buildDelta();
        clearPending();
        reset = false;
        return result;
    }

    private SceneDelta buildDelta() {
        return new SceneDelta(
                reset,
                new SceneTransaction.Upserts(
                        sorted(textures), sorted(materials), sorted(meshes), sorted(instances), sorted(lights)
                ),
                new SceneTransaction.Removals(
                        sortedIds(removedTextures), sortedIds(removedMaterials), sortedIds(removedMeshes),
                        sortedIds(removedInstances), sortedIds(removedLights)
                )
        );
    }

    public synchronized boolean hasPendingChanges() {
        return reset || !textures.isEmpty() || !materials.isEmpty() || !meshes.isEmpty()
                || !instances.isEmpty() || !lights.isEmpty() || !removedTextures.isEmpty()
                || !removedMaterials.isEmpty() || !removedMeshes.isEmpty() || !removedInstances.isEmpty()
                || !removedLights.isEmpty();
    }

    public synchronized int pendingValueCount() {
        return textures.size() + materials.size() + meshes.size() + instances.size() + lights.size()
                + removedTextures.size() + removedMaterials.size() + removedMeshes.size()
                + removedInstances.size() + removedLights.size();
    }

    private void clearPending() {
        textures.clear();
        materials.clear();
        meshes.clear();
        instances.clear();
        lights.clear();
        removedTextures.clear();
        removedMaterials.clear();
        removedMeshes.clear();
        removedInstances.clear();
        removedLights.clear();
    }

    private static <T> void removePublished(Iterable<T> values, Map<Long, T> current) {
        for (T value : values) {
            long id = idOf(value);
            if (Objects.equals(current.get(id), value)) {
                current.remove(id);
            }
        }
    }

    private static <T> void removePublishedRemovals(
            java.nio.LongBuffer ids,
            Map<Long, T> current,
            Set<Long> removals
    ) {
        while (ids.hasRemaining()) {
            long id = ids.get();
            // A current upsert supersedes a removal observed by the accepted batch.
            if (!current.containsKey(id)) {
                removals.remove(id);
            }
        }
    }

    private static long nextGeneration(long generation) {
        return generation == Long.MAX_VALUE ? 1L : generation + 1L;
    }

    private static <T> void upsert(T value, Map<Long, T> values, Set<Long> removals) {
        Objects.requireNonNull(value, "value");
        long id = idOf(value);
        values.put(id, value);
        removals.remove(id);
    }

    private static <T> void remove(long id, Map<Long, T> values, Set<Long> removals) {
        if (id < 0L) {
            throw new IllegalArgumentException("asset id must not be negative");
        }
        values.remove(id);
        removals.add(id);
    }

    private static <T> void mergeRemovals(
            java.nio.LongBuffer ids,
            Map<Long, T> values,
            Set<Long> removals,
            java.util.function.LongPredicate resident
    ) {
        while (ids.hasRemaining()) {
            long id = ids.get();
            values.remove(id);
            if (resident.test(id)) {
                removals.add(id);
            } else {
                removals.remove(id);
            }
        }
    }

    private static long idOf(Object value) {
        return switch (value) {
            case TextureAsset texture -> texture.id();
            case MaterialAsset material -> material.id();
            case MeshAsset mesh -> mesh.id();
            case SceneInstance instance -> instance.id();
            case SceneLight light -> light.id();
            default -> throw new IllegalArgumentException("unsupported scene asset: " + value.getClass());
        };
    }

    private static <T> List<T> sorted(Map<Long, T> values) {
        ArrayList<T> result = new ArrayList<>(values.values());
        result.sort(Comparator.comparingLong(SceneDeltaAccumulator::idOf));
        return List.copyOf(result);
    }

    private static long[] sortedIds(Set<Long> values) {
        long[] result = new long[values.size()];
        int index = 0;
        for (long value : values) {
            result[index++] = value;
        }
        java.util.Arrays.sort(result);
        return result;
    }

    public record PendingBatch(SceneDelta delta, long mutationGeneration, long resetGeneration) {
        public PendingBatch {
            Objects.requireNonNull(delta, "delta");
            if (mutationGeneration <= 0L || resetGeneration < 0L) {
                throw new IllegalArgumentException("pending batch generations are invalid");
            }
        }
    }
}
