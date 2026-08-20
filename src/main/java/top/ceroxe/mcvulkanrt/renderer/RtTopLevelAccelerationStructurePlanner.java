package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/**
 * Bounded TLAS planner using one update-capable identity per scene stream.
 *
 * <p>An update is admitted only when the caller proves that the previous trace use is fence-idle.
 * This prevents the common performance/correctness failure where a fast CPU overwrites an AS
 * still consumed by the GPU. Equal instance lists emit no build at all.</p>
 */
public final class RtTopLevelAccelerationStructurePlanner implements AutoCloseable {
    private AccelerationStructureResource resource;
    private long nextResourceId;
    private List<AccelerationStructureInstance> instances;
    private AccelerationStructureResource pendingResource;
    private List<AccelerationStructureInstance> pendingInstances;
    private BuildTopLevelAccelerationStructureCommand pendingBuild;
    private Optional<AccelerationStructureResource> pendingPredecessor = Optional.empty();
    private boolean initialized;
    private boolean closed;

    public RtTopLevelAccelerationStructurePlanner(long resourceId) {
        if (resourceId < 0L) throw new IllegalArgumentException("resourceId must not be negative");
        resource = new AccelerationStructureResource(new RenderResourceId(resourceId),
                ResourceVersion.initial(), AccelerationStructureKind.TOP_LEVEL, true);
        nextResourceId = Math.addExact(resourceId, 1L);
    }

    /**
     * Stages an exact instance-list update.  The update becomes visible to the next frame only
     * after {@link #commit()}; a rejected command must call {@link #rollback()}.
     */
    public Plan resolve(List<? extends AccelerationStructureInstance> next, boolean previousTraceComplete) {
        guard();
        List<AccelerationStructureInstance> checked = List.copyOf(Objects.requireNonNull(next, "instances"));
        if (checked.isEmpty()) throw new IllegalArgumentException("TLAS requires at least one instance");
        if (pendingInstances != null) {
            if (!pendingInstances.equals(checked)) {
                throw new IllegalStateException("one prepared frame contains conflicting TLAS instance lists");
            }
            return new Plan(pendingResource, Optional.of(pendingBuild), pendingPredecessor, true);
        }
        if (initialized && instances.equals(checked)) return new Plan(resource, Optional.empty(), false);
        if (initialized && !previousTraceComplete) {
            throw new IllegalStateException("TLAS replacement would retire an in-flight trace");
        }
        boolean shapeCompatible = initialized && instances.size() == checked.size();
        AccelerationStructureBuildMode mode = shapeCompatible
                ? AccelerationStructureBuildMode.UPDATE : AccelerationStructureBuildMode.BUILD;
        AccelerationStructureResource target = !initialized
                ? resource : shapeCompatible ? resource : newResource();
        pendingInstances = checked;
        pendingResource = target;
        pendingPredecessor = !initialized || shapeCompatible ? Optional.empty() : Optional.of(resource);
        pendingBuild = new BuildTopLevelAccelerationStructureCommand(target, mode, checked);
        return new Plan(target, Optional.of(pendingBuild), pendingPredecessor, true);
    }

    /** Publishes the staged instance list after the RT command was accepted. */
    public void commit() {
        guard();
        if (pendingInstances == null) return;
        resource = Objects.requireNonNull(pendingResource, "pendingResource");
        if (pendingResource.id().value() >= nextResourceId) {
            nextResourceId = Math.addExact(pendingResource.id().value(), 1L);
        }
        instances = pendingInstances;
        initialized = true;
        pendingResource = null;
        pendingInstances = null;
        pendingBuild = null;
        pendingPredecessor = Optional.empty();
    }

    /** Discards the staged update without changing the last accepted TLAS contents. */
    public void rollback() {
        guard();
        pendingInstances = null;
        pendingResource = null;
        pendingBuild = null;
        pendingPredecessor = Optional.empty();
    }

    public AccelerationStructureResource resource() {
        guard();
        return resource;
    }

    @Override
    public void close() {
        closed = true;
        pendingInstances = null;
        pendingResource = null;
        pendingBuild = null;
        pendingPredecessor = Optional.empty();
        instances = null;
    }

    private AccelerationStructureResource newResource() {
        long id = nextResourceId;
        return new AccelerationStructureResource(new RenderResourceId(id), ResourceVersion.initial(),
                AccelerationStructureKind.TOP_LEVEL, true);
    }

    private void guard() {
        if (closed) throw new IllegalStateException("TLAS planner is closed");
    }

    public record Plan(AccelerationStructureResource resource,
            Optional<BuildTopLevelAccelerationStructureCommand> build,
            Optional<AccelerationStructureResource> predecessor, boolean changed) {
        public Plan(AccelerationStructureResource resource,
                Optional<BuildTopLevelAccelerationStructureCommand> build, boolean changed) {
            this(resource, build, Optional.empty(), changed);
        }

        public Plan {
            resource = Objects.requireNonNull(resource, "resource");
            build = Objects.requireNonNull(build, "build");
            predecessor = Objects.requireNonNull(predecessor, "predecessor");
            if (!changed && build.isPresent()) throw new IllegalArgumentException("unchanged TLAS has a build");
            if (changed && build.isEmpty()) throw new IllegalArgumentException("changed TLAS has no build");
            if (!changed && predecessor.isPresent()) {
                throw new IllegalArgumentException("unchanged TLAS has a predecessor");
            }
            if (predecessor.isPresent() && predecessor.orElseThrow().equals(resource)) {
                throw new IllegalArgumentException("TLAS predecessor cannot be the active resource");
            }
        }
    }
}
