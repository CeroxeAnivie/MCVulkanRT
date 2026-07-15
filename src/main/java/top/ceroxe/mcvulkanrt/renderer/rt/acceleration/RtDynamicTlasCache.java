package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Owns the high-churn animated-instance TLAS separately from terrain.
 *
 * <p>Minecraft ModelPart animation changes many cube transforms every rendered
 * frame.  Terrain instance slots are persistent and must not be copied into
 * that update stream.  This cache therefore has its own bounded physical slot
 * table and descriptor-generation retirement queue.</p>
 */
public final class RtDynamicTlasCache implements AutoCloseable {
    /*
     * Transform-only Minecraft animation can advance far faster than a human
     * can observe a new acceleration structure.  UE keeps primitive data
     * dirty independently and coalesces BLAS/TLAS work to a bounded cadence;
     * retain that split here while topology and geometry changes remain
     * immediate correctness barriers.
     */
    private static final long TRANSFORM_ONLY_UPDATE_INTERVAL_NANOS = 8_000_000L;
    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final long placeholderBlasDeviceAddress;
    private RtAccelerationStructure current;
    private Pending pending;
    /* Completion is retained until a descriptor generation can safely own it. */
    private Update unbound;
    private final List<Retired> retired = new ArrayList<>();
    private int capacity;
    private long builtRevision = -1L;
    private long builtTopologyRevision = -1L;
    private long builtGeometryRevision = -1L;
    private long builtTransformRevision = -1L;
    private int builtInstanceLayoutHash;
    private long submissions;
    private long updates;
    private long completions;
    private long inputInstances;
    private long physicalInstances;
    private long nextTransformOnlyUpdateNanos;
    private boolean closed;

    public RtDynamicTlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            long placeholderBlasDeviceAddress
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L || placeholderBlasDeviceAddress == 0L || scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("invalid dynamic TLAS device resources");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        this.scratchAlignmentBytes = scratchAlignmentBytes;
        this.placeholderBlasDeviceAddress = placeholderBlasDeviceAddress;
    }

    public synchronized Update process(RtDynamicBlasCache.TlasBuildInput input) {
        Objects.requireNonNull(input, "input");
        if (closed) {
            throw new IllegalStateException("dynamic TLAS cache is closed");
        }
        int candidateLayoutHash = layoutHash(input.instances());
        Update completed = poll();
        if (completed != null) {
            unbound = completed;
        }
        if (unbound != null && unbound.instanceLayoutHash() != candidateLayoutHash) {
            /* This completion has never entered a descriptor generation. */
            current.close();
            current = null;
            unbound = null;
            builtRevision = -1L;
            builtTopologyRevision = -1L;
            builtGeometryRevision = -1L;
            builtTransformRevision = -1L;
            builtInstanceLayoutHash = 0;
        }
        if (unbound != null) {
            return unbound;
        }
        if (isTransformOnlySuccessor(input, candidateLayoutHash)
                && System.nanoTime() < nextTransformOnlyUpdateNanos) {
            return null;
        }
        if (pending != null || input.pendingBuild()
                || (input.revision() == builtRevision && candidateLayoutHash == builtInstanceLayoutHash)) {
            return null;
        }
        List<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(input.instances());
        int active = instances.size();
        int nextCapacity = RtWorldTlasCache.persistentInstanceCapacity(Math.max(1, active), capacity);
        while (instances.size() < nextCapacity) {
            instances.add(RtAccelerationStructure.TlasInstance.inactive(placeholderBlasDeviceAddress));
        }
        boolean update = current != null && nextCapacity == capacity;
        RtAccelerationStructure.WorldTlasBuildSubmission submission = update
                ? RtAccelerationStructure.submitWorldTlasUpdateAsync(
                        device, allocator, commandContext, scratchAlignmentBytes, current, instances)
                : RtAccelerationStructure.submitWorldTlasAsync(
                        device, allocator, commandContext, scratchAlignmentBytes, instances);
        pending = new Pending(submission, input.revision(), input.topologyRevision(), input.geometryRevision(),
                input.transformRevision(), candidateLayoutHash, input.dynamicScene(), active, nextCapacity, update);
        submissions++;
        if (update) {
            updates++;
        }
        inputInstances += active;
        physicalInstances += nextCapacity;
        if (isTransformOnlySuccessor(input, candidateLayoutHash)) {
            nextTransformOnlyUpdateNanos = System.nanoTime() + TRANSFORM_ONLY_UPDATE_INTERVAL_NANOS;
        } else {
            nextTransformOnlyUpdateNanos = 0L;
        }
        return null;
    }

    synchronized RtAccelerationStructure current() {
        return current;
    }

    synchronized boolean ready() {
        return current != null;
    }

    synchronized boolean structureCurrent(RtDynamicBlasCache dynamic) {
        Objects.requireNonNull(dynamic, "dynamic");
        return current != null && builtTopologyRevision == dynamic.topologyRevision()
                && builtGeometryRevision == dynamic.geometryRevision();
    }

    synchronized boolean transformCurrent(RtDynamicBlasCache dynamic) {
        Objects.requireNonNull(dynamic, "dynamic");
        return structureCurrent(dynamic) && builtTransformRevision == dynamic.transformRevision();
    }

    public synchronized void commitBound(Update update, long retiredDescriptorGeneration) {
        Objects.requireNonNull(update, "update");
        if (current != update.topLevelAccelerationStructure()) {
            throw new IllegalStateException("cannot bind stale dynamic TLAS update");
        }
        if (unbound != update) {
            throw new IllegalStateException("cannot bind dynamic TLAS update that is not awaiting descriptor ownership");
        }
        unbound = null;
        if (update.previous() != null) {
            retired.add(new Retired(update.previous(), retiredDescriptorGeneration));
        }
    }

    public synchronized void releaseRetiredThrough(long completedDescriptorGeneration) {
        for (int index = retired.size() - 1; index >= 0; index--) {
            Retired candidate = retired.get(index);
            if (candidate.descriptorGeneration() <= completedDescriptorGeneration) {
                retired.remove(index).accelerationStructure().close();
            }
        }
    }

    public synchronized String summary() {
        return "dynamicTlas{ready=" + (current != null) + ", pending=" + (pending != null)
                + ", capacity=" + capacity + ", builtRevision=" + builtRevision
                + ", transformRevision=" + builtTransformRevision + ", submissions=" + submissions
                + ", updates=" + updates + ", completions=" + completions
                + ", inputInstances=" + inputInstances + ", physicalInstances=" + physicalInstances + "}";
    }

    private Update poll() {
        if (pending == null) {
            return null;
        }
        RtAccelerationStructure.CompletedWorldTlasBuild completed = pending.submission().completeIfReady();
        if (completed == null) {
            return null;
        }
        Pending completedPending = pending;
        pending = null;
        RtAccelerationStructure previous = current;
        current = completed.accelerationStructure();
        capacity = completedPending.capacity();
        builtRevision = completedPending.revision();
        builtTopologyRevision = completedPending.topologyRevision();
        builtGeometryRevision = completedPending.geometryRevision();
        builtTransformRevision = completedPending.transformRevision();
        builtInstanceLayoutHash = completedPending.instanceLayoutHash();
        completions++;
        return new Update(current, previous, builtRevision, builtTopologyRevision, builtGeometryRevision,
                builtTransformRevision, builtInstanceLayoutHash, completedPending.dynamicScene(),
                completedPending.activeInstances(), capacity);
    }

    private static int layoutHash(List<RtAccelerationStructure.TlasInstance> instances) {
        int result = 1;
        for (RtAccelerationStructure.TlasInstance instance : instances) {
            result = 31 * result + instance.customIndex();
            result = 31 * result + Long.hashCode(instance.blasDeviceAddress());
        }
        return result;
    }

    private boolean isTransformOnlySuccessor(
            RtDynamicBlasCache.TlasBuildInput input,
            int candidateLayoutHash
    ) {
        return current != null
                && input.topologyRevision() == builtTopologyRevision
                && input.geometryRevision() == builtGeometryRevision
                && candidateLayoutHash == builtInstanceLayoutHash
                && input.transformRevision() != builtTransformRevision;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (pending != null) {
            pending.submission().close();
            pending = null;
        }
        unbound = null;
        if (current != null) {
            current.close();
            current = null;
        }
        for (Retired candidate : retired) {
            candidate.accelerationStructure().close();
        }
        retired.clear();
    }

    public record Update(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtAccelerationStructure previous,
            long revision,
            long topologyRevision,
            long geometryRevision,
            long transformRevision,
            int instanceLayoutHash,
            DynamicRenderScene dynamicScene,
            int activeInstances,
            int capacity
    ) { }

    private record Pending(
            RtAccelerationStructure.WorldTlasBuildSubmission submission,
            long revision,
            long topologyRevision,
            long geometryRevision,
            long transformRevision,
            int instanceLayoutHash,
            DynamicRenderScene dynamicScene,
            int activeInstances,
            int capacity,
            boolean update
    ) { }

    private record Retired(RtAccelerationStructure accelerationStructure, long descriptorGeneration) { }
}
