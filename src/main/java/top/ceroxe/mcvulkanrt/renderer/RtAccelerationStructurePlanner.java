package top.ceroxe.mcvulkanrt.renderer;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
    private final Map<GeometryIdentity, Entry> current = new HashMap<>();
    private final Map<GeometryIdentity, Entry> pending = new HashMap<>();
    private long nextId = Long.MAX_VALUE;
    private long pendingStartId;
    private boolean hasPendingIds;
    private boolean closed;

    public RtAccelerationStructurePlanner(int maximumEntries) {
        if (maximumEntries <= 0) throw new IllegalArgumentException("maximumEntries must be positive");
        this.maximumEntries = maximumEntries;
    }

    /**
     * Stages one exact geometry identity.  The returned plan is provisional until {@link #commit()};
     * callers must invoke {@link #rollback()} when the enclosing command is rejected.
     */
    public Plan resolve(RayTracingGeometryMapper.MappedGeometry geometry) {
        guard();
        Objects.requireNonNull(geometry, "geometry");
        GeometryIdentity identity = GeometryIdentity.from(geometry.key());
        Entry staged = pending.get(identity);
        if (staged != null) {
            if (!staged.key.equals(geometry.key())) {
                throw new IllegalStateException("one prepared frame contains two geometry versions for one identity");
            }
            return new Plan(staged.resource, Optional.empty(), Optional.empty(), false);
        }
        Entry previous = current.get(identity);
        if (previous != null && previous.key.equals(geometry.key())) {
            return new Plan(previous.resource, Optional.empty(), Optional.empty(), false);
        }
        int pendingNewEntries = 0;
        for (GeometryIdentity stagedIdentity : pending.keySet()) {
            if (!current.containsKey(stagedIdentity)) pendingNewEntries++;
        }
        if (previous == null && current.size() + pendingNewEntries >= maximumEntries) {
            throw new IllegalStateException("BLAS planner capacity exceeded");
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
                        java.util.List.of(geometry.geometry()));
        pending.put(identity, new Entry(geometry.key(), resource));
        return new Plan(resource, Optional.of(build), previous == null ? Optional.empty() : Optional.of(previous.resource), true);
    }

    /** Publishes all geometry identities staged by the current accepted RT command. */
    public void commit() {
        guard();
        current.putAll(pending);
        pending.clear();
        hasPendingIds = false;
    }

    /** Drops all geometry identities staged by a rejected or failed RT command. */
    public void rollback() {
        guard();
        pending.clear();
        if (hasPendingIds) nextId = pendingStartId;
        hasPendingIds = false;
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
    }

    private void guard() {
        if (closed) throw new IllegalStateException("BLAS planner is closed");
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
            RayTracingGeometryMapper.PositionBinding position
    ) {
        static GeometryIdentity from(RayTracingGeometryMapper.GeometryKey key) {
            return new GeometryIdentity(key.vertexBuffer(), key.vertexOffset(), key.vertexLength(), key.indexBuffer(),
                    key.indexOffset(), key.indexLength(), key.indexEncoding(), key.vertexStride(), key.vertexCount(),
                    key.elementCount(), key.baseVertex(), key.position());
        }
    }

    private record Entry(RayTracingGeometryMapper.GeometryKey key, AccelerationStructureResource resource) {
    }
}
