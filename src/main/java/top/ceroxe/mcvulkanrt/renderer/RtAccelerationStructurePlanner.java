package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.RenderResourceId;

/**
 * Render-thread-confined, bounded BLAS identity planner.
 *
 * <p>Equivalent captured content reuses one AS identity. A content-version change creates one
 * replacement and returns the predecessor for evidence-gated destruction; no background queue or
 * historical scene list is retained. The caller must not destroy the predecessor until every
 * submission that referenced it reports completion.</p>
 */
public final class RtAccelerationStructurePlanner implements AutoCloseable {
    private final int maximumEntries;
    private final Map<GeometryGroupIdentity, Entry> current = new HashMap<>();
    private final Map<GeometryGroupIdentity, Entry> pending = new HashMap<>();
    private final Set<GeometryGroupIdentity> usedIdentities = new HashSet<>();
    private final Set<GeometryGroupIdentity> staleIdentities = new HashSet<>();
    private long nextId = Long.MAX_VALUE;
    private long pendingStartId;
    private boolean hasPendingIds;
    private boolean frameOpen;
    private boolean retirementsPrepared;
    private boolean closed;

    public RtAccelerationStructurePlanner(int maximumEntries) {
        if (maximumEntries <= 0) throw new IllegalArgumentException("maximumEntries must be positive");
        this.maximumEntries = maximumEntries;
    }

    /** Opens one provisional scene transaction without mutating the last accepted scene. */
    public void beginFrame() {
        guard();
        if (frameOpen || !pending.isEmpty() || hasPendingIds) {
            throw new IllegalStateException("previous BLAS frame has no outcome");
        }
        usedIdentities.clear();
        staleIdentities.clear();
        retirementsPrepared = false;
        frameOpen = true;
    }

    /**
     * Stages one exact geometry identity.  The returned plan is provisional until {@link #commit()};
     * callers must invoke {@link #rollback()} when the enclosing command is rejected.
     */
    public Plan resolve(RayTracingGeometryMapper.MappedGeometry geometry) {
        return resolve(List.of(Objects.requireNonNull(geometry, "geometry")));
    }

    /** Stages one BLAS containing an ordered group of geometry segments. */
    public Plan resolve(List<RayTracingGeometryMapper.MappedGeometry> geometries) {
        guard();
        requireOpenFrame();
        if (retirementsPrepared) {
            throw new IllegalStateException("BLAS geometry cannot be resolved after retirement planning");
        }
        List<RayTracingGeometryMapper.MappedGeometry> checked = List.copyOf(
                Objects.requireNonNull(geometries, "geometries"));
        if (checked.isEmpty()) throw new IllegalArgumentException("BLAS geometry group is empty");
        GeometryGroupIdentity identity = GeometryGroupIdentity.from(checked);
        List<RayTracingGeometryMapper.GeometryKey> keys = checked.stream()
                .map(RayTracingGeometryMapper.MappedGeometry::key).toList();
        if (usedIdentities.add(identity) && usedIdentities.size() > maximumEntries) {
            throw new IllegalStateException("BLAS planner capacity exceeded");
        }
        Entry staged = pending.get(identity);
        if (staged != null) {
            if (!staged.keys.equals(keys)) {
                throw new IllegalStateException("one prepared frame contains two geometry versions for one BLAS group");
            }
            return new Plan(staged.resource, Optional.empty(), Optional.empty(), false);
        }
        Entry previous = current.get(identity);
        if (previous != null && previous.keys.equals(keys)) {
            return new Plan(previous.resource, Optional.empty(), Optional.empty(), false);
        }
        if (!hasPendingIds) {
            pendingStartId = nextId;
            hasPendingIds = true;
        }
        AccelerationStructureResource resource = new AccelerationStructureResource(
                new RenderResourceId(nextId--), ResourceVersion.initial(),
                top.ceroxe.rt.renderer.api.AccelerationStructureKind.BOTTOM_LEVEL, false);
        BuildBottomLevelAccelerationStructureCommand build =
                new BuildBottomLevelAccelerationStructureCommand(resource, AccelerationStructureBuildMode.BUILD,
                        checked.stream().map(RayTracingGeometryMapper.MappedGeometry::geometry).toList());
        pending.put(identity, new Entry(keys, resource));
        return new Plan(resource, Optional.of(build), previous == null ? Optional.empty() : Optional.of(previous.resource), true);
    }

    /**
     * Stages destruction of accepted BLAS identities absent from the next scene.
     *
     * <p>The returned resources remain owned by {@code current} until {@link #commit()}. This is
     * required because command rejection must leave the previous accepted scene completely
     * reusable. Version replacements are intentionally excluded: {@link Plan#predecessor()} owns
     * that retirement, so one resource can never be destroyed twice.</p>
     */
    public List<AccelerationStructureResource> retireUnused() {
        guard();
        requireOpenFrame();
        if (retirementsPrepared) {
            throw new IllegalStateException("BLAS retirements were already prepared");
        }
        ArrayList<AccelerationStructureResource> retirements = new ArrayList<>();
        for (Map.Entry<GeometryGroupIdentity, Entry> entry : current.entrySet()) {
            if (usedIdentities.contains(entry.getKey())) continue;
            staleIdentities.add(entry.getKey());
            retirements.add(entry.getValue().resource);
        }
        retirementsPrepared = true;
        return List.copyOf(retirements);
    }

    /** Publishes all geometry identities staged by the current accepted RT command. */
    public void commit() {
        guard();
        requireOpenFrame();
        if (!retirementsPrepared) {
            throw new IllegalStateException("BLAS frame committed before unused identities were retired");
        }
        current.keySet().removeAll(staleIdentities);
        current.putAll(pending);
        finishFrame();
    }

    /** Drops all geometry identities staged by a rejected or failed RT command. */
    public void rollback() {
        guard();
        pending.clear();
        if (hasPendingIds) nextId = pendingStartId;
        finishFrame();
    }

    public int size() {
        return current.size();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        pending.clear();
        current.clear();
        usedIdentities.clear();
        staleIdentities.clear();
    }

    private void guard() {
        if (closed) throw new IllegalStateException("BLAS planner is closed");
    }

    private void requireOpenFrame() {
        if (!frameOpen) throw new IllegalStateException("BLAS frame has not begun");
    }

    private void finishFrame() {
        pending.clear();
        usedIdentities.clear();
        staleIdentities.clear();
        hasPendingIds = false;
        retirementsPrepared = false;
        frameOpen = false;
    }

    public record Plan(AccelerationStructureResource resource,
            Optional<BuildBottomLevelAccelerationStructureCommand> build,
            Optional<AccelerationStructureResource> predecessor, boolean changed) {
        public Plan {
            resource = Objects.requireNonNull(resource, "resource");
            build = Objects.requireNonNull(build, "build");
            predecessor = Objects.requireNonNull(predecessor, "predecessor");
            if (!changed && (build.isPresent() || predecessor.isPresent())) {
                throw new IllegalArgumentException("unchanged BLAS plan cannot carry build or predecessor");
            }
            if (changed && build.isEmpty()) throw new IllegalArgumentException("changed BLAS plan needs a build");
        }
    }

    private record GeometryIdentity(
            top.ceroxe.mcvulkanrt.semantic.SemanticResourceId vertexBuffer,
            long vertexOffset,
            long vertexLength,
            top.ceroxe.mcvulkanrt.semantic.SemanticResourceId indexBuffer,
            long indexOffset,
            long indexLength,
            top.ceroxe.mcvulkanrt.semantic.SemanticDrawState.IndexEncoding indexEncoding,
            int vertexStride,
            int vertexCount,
            int elementCount,
            int baseVertex,
            top.ceroxe.mcvulkanrt.semantic.PipelineState.PrimitiveTopology topology,
            RayTracingGeometryMapper.PositionBinding position
    ) {
        static GeometryIdentity from(RayTracingGeometryMapper.GeometryKey key) {
            return new GeometryIdentity(key.vertexBuffer(), key.vertexOffset(), key.vertexLength(), key.indexBuffer(),
                    key.indexOffset(), key.indexLength(), key.indexEncoding(), key.vertexStride(), key.vertexCount(),
                    key.elementCount(), key.baseVertex(), key.topology(), key.position());
        }
    }

    private record GeometryGroupIdentity(List<GeometryIdentity> geometries) {
        private GeometryGroupIdentity {
            geometries = List.copyOf(Objects.requireNonNull(geometries, "geometries"));
            if (geometries.isEmpty()) throw new IllegalArgumentException("BLAS group identity is empty");
        }

        private static GeometryGroupIdentity from(List<RayTracingGeometryMapper.MappedGeometry> geometries) {
            return new GeometryGroupIdentity(geometries.stream()
                    .map(RayTracingGeometryMapper.MappedGeometry::key)
                    .map(GeometryIdentity::from).toList());
        }
    }

    private record Entry(List<RayTracingGeometryMapper.GeometryKey> keys,
            AccelerationStructureResource resource) {
        private Entry {
            keys = List.copyOf(Objects.requireNonNull(keys, "keys"));
            resource = Objects.requireNonNull(resource, "resource");
        }
    }
}
