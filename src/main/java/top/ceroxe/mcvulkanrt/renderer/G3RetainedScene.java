package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AccelerationStructureTriangleGeometry;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.BuildBottomLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.BuildTopLevelAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/**
 * G3 retained-scene state machine.  It is deliberately independent of Minecraft and of the
 * capture thread: a prepared plan is provisional until commit, while rollback leaves the last
 * accepted geometry and TLAS untouched.
 */
public final class G3RetainedScene implements AutoCloseable {
    private final int maximumGeometry;
    private final Map<GeometryIdentity, AccelerationStructureResource> accepted = new HashMap<>();
    private final Map<GeometryIdentity, AccelerationStructureResource> staged = new HashMap<>();
    private final Set<GeometryIdentity> used = new HashSet<>();
    private final AccelerationStructureResource tlas;
    private List<AccelerationStructureInstance> acceptedInstances = List.of();
    private List<AccelerationStructureInstance> stagedInstances = List.of();
    private long nextResourceId = 0x5305_0000L;
    private boolean frameOpen;
    private boolean committedOutcome;
    private boolean closed;

    public G3RetainedScene(int maximumGeometry, long tlasResourceId) {
        if (maximumGeometry <= 0 || tlasResourceId <= 0L) throw new IllegalArgumentException("invalid scene limits");
        this.maximumGeometry = maximumGeometry;
        this.tlas = new AccelerationStructureResource(new RenderResourceId(tlasResourceId),
                ResourceVersion.initial(), top.ceroxe.rt.renderer.api.AccelerationStructureKind.TOP_LEVEL, true);
    }

    public void begin() {
        guard();
        if (frameOpen) throw new IllegalStateException("retained scene already has a prepared frame");
        staged.clear();
        used.clear();
        stagedInstances = List.of();
        frameOpen = true;
    }

    public GeometryPlan geometry(long contentIdentity, AccelerationStructureTriangleGeometry geometry) {
        guardOpen();
        if (contentIdentity <= 0L || geometry == null) throw new IllegalArgumentException("invalid geometry");
        GeometryIdentity identity = new GeometryIdentity(contentIdentity, geometry);
        used.add(identity);
        if (used.size() > maximumGeometry) throw new IllegalStateException("retained geometry limit exceeded");
        AccelerationStructureResource resource = staged.get(identity);
        if (resource != null) return new GeometryPlan(identity, resource, null, false);
        resource = accepted.get(identity);
        if (resource != null) return new GeometryPlan(identity, resource, null, false);
        resource = new AccelerationStructureResource(new RenderResourceId(nextResourceId++),
                ResourceVersion.initial(), top.ceroxe.rt.renderer.api.AccelerationStructureKind.BOTTOM_LEVEL, false);
        staged.put(identity, resource);
        return new GeometryPlan(identity, resource,
                new BuildBottomLevelAccelerationStructureCommand(resource, AccelerationStructureBuildMode.BUILD,
                        List.of(geometry)), true);
    }

    public TlasPlan instances(List<AccelerationStructureInstance> instances) {
        guardOpen();
        List<AccelerationStructureInstance> checked = List.copyOf(Objects.requireNonNull(instances, "instances"));
        if (checked.isEmpty()) throw new IllegalArgumentException("TLAS requires one or more instances");
        if (checked.size() > maximumGeometry) throw new IllegalStateException("retained instance limit exceeded");
        for (AccelerationStructureInstance instance : checked) {
            if (!usedResource(instance.bottomLevel())) throw new IllegalArgumentException("instance references unplanned BLAS");
        }
        stagedInstances = checked;
        boolean changed = !checked.equals(acceptedInstances);
        return new TlasPlan(tlas, changed ? new BuildTopLevelAccelerationStructureCommand(tlas,
                acceptedInstances.isEmpty() ? AccelerationStructureBuildMode.BUILD : AccelerationStructureBuildMode.UPDATE,
                checked) : null, changed);
    }

    public List<AccelerationStructureResource> retirements() {
        guardOpen();
        ArrayList<AccelerationStructureResource> result = new ArrayList<>();
        for (Map.Entry<GeometryIdentity, AccelerationStructureResource> entry : accepted.entrySet()) {
            if (!used.contains(entry.getKey())) result.add(entry.getValue());
        }
        return List.copyOf(result);
    }

    public void commit() {
        guardOpen();
        if (stagedInstances.isEmpty()) throw new IllegalStateException("retained scene has no TLAS instance plan");
        accepted.keySet().removeIf(identity -> !used.contains(identity));
        accepted.putAll(staged);
        acceptedInstances = stagedInstances;
        staged.clear();
        used.clear();
        frameOpen = false;
        committedOutcome = true;
    }

    public void rollback() {
        guardOpen();
        staged.clear();
        used.clear();
        stagedInstances = List.of();
        frameOpen = false;
    }

    public int blasCount() { return accepted.size(); }
    public int tlasInstanceCount() { return acceptedInstances.size(); }
    public AccelerationStructureResource tlas() { return tlas; }
    public boolean hasCommittedOutcome() { return committedOutcome; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        accepted.clear(); staged.clear(); used.clear(); acceptedInstances = List.of(); stagedInstances = List.of();
    }

    private boolean usedResource(AccelerationStructureResource resource) {
        return staged.containsValue(resource) || accepted.containsValue(resource);
    }
    private void guard() { if (closed) throw new IllegalStateException("retained scene is closed"); }
    private void guardOpen() { guard(); if (!frameOpen) throw new IllegalStateException("retained scene frame is not open"); }

    public record GeometryIdentity(long contentIdentity, AccelerationStructureTriangleGeometry geometry) {
        public GeometryIdentity { if (contentIdentity <= 0L || geometry == null) throw new IllegalArgumentException(); }
    }
    public record GeometryPlan(GeometryIdentity identity, AccelerationStructureResource resource,
            BuildBottomLevelAccelerationStructureCommand build, boolean changed) {}
    public record TlasPlan(AccelerationStructureResource resource, BuildTopLevelAccelerationStructureCommand build,
            boolean changed) {}
}
