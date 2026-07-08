package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * BLAS cache for renderer-owned dynamic geometry.
 *
 * <p>The UE-style rule mirrored here is that dynamic scene facts are gathered
 * for a frame, converted into renderer-owned geometry, and then added to the RT
 * scene as real instances. This cache deliberately tracks revision lifetimes so
 * a completed TLAS or pending frame can keep referencing the old dynamic BLAS
 * until the world TLAS cache says it is no longer protected.</p>
 */
final class RtDynamicBlasCache implements AutoCloseable {
    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final List<RetiredDynamicBlas> retiredDynamicBlases = new ArrayList<>();
    private RtAccelerationStructure dynamicBlas;
    private RtSceneMaterialTable.SectionMaterial dynamicMaterial;
    private PendingDynamicBlasBuild pendingBuild;
    private long revision;
    private long latestObservedSceneRevision;
    private long activeMeshRevision;
    private long submittedBuilds;
    private long completedBuilds;
    private long buildPollsNotReady;
    private long closeWaits;
    private long discardedCompletedBuilds;
    private long clears;
    private long primitiveCount;
    private long faceCount;
    private long triangleCount;
    private long totalTrianglesBuilt;
    private long dynamicBlasBytes;
    private long retiredDynamicBlasBytes;
    private long peakRetiredDynamicBlasBytes;
    private long lastBuildLatencyMillis;
    private long maxBuildLatencyMillis;
    private boolean closed;

    RtDynamicBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
    }

    synchronized boolean acceptDynamicScene(DynamicRenderScene scene) {
        Objects.requireNonNull(scene, "scene");
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        if (!scene.hasSceneUpdate()) {
            return false;
        }
        latestObservedSceneRevision = Math.max(latestObservedSceneRevision, scene.revision());

        RtDynamicTriangleMesh mesh = RtDynamicTriangleMesh.fromScene(scene);
        if (mesh == null) {
            return clearDynamicGeometry(scene.revision());
        }
        if (mesh.revision() <= activeMeshRevision && pendingBuild == null) {
            return false;
        }
        replacePendingBuild(null);
        RtAccelerationStructure.DynamicBlasBuildSubmission submission =
                RtAccelerationStructure.submitDynamicBlasAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        mesh
                );
        pendingBuild = new PendingDynamicBlasBuild(submission, mesh);
        submittedBuilds++;
        return true;
    }

    synchronized void processFrameBudget() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        PendingDynamicBlasBuild pending = pendingBuild;
        if (pending == null) {
            return;
        }
        RtAccelerationStructure.CompletedDynamicBlasBuild completed = pending.submission().completeIfReady();
        if (completed == null) {
            buildPollsNotReady++;
            return;
        }
        pendingBuild = null;
        completedBuilds++;
        long elapsedMillis = completed.elapsedNanos() / 1_000_000L;
        lastBuildLatencyMillis = elapsedMillis;
        maxBuildLatencyMillis = Math.max(maxBuildLatencyMillis, elapsedMillis);

        if (completed.mesh().revision() < latestObservedSceneRevision) {
            discardedCompletedBuilds++;
            completed.accelerationStructure().close();
            return;
        }

        RtAccelerationStructure previous = dynamicBlas;
        if (previous != null) {
            retireDynamicBlas(revision + 1L, previous);
        }
        dynamicBlas = completed.accelerationStructure();
        dynamicMaterial = completed.mesh().material();
        activeMeshRevision = completed.mesh().revision();
        primitiveCount = completed.mesh().primitiveCount();
        faceCount = completed.mesh().faceCount();
        triangleCount = completed.mesh().triangleCount();
        totalTrianglesBuilt += completed.mesh().triangleCount();
        dynamicBlasBytes = dynamicBlas.storageBytes();
        revision++;
    }

    synchronized TlasBuildInput snapshotTlasBuildInput(int customIndex) {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        if (customIndex < 0) {
            throw new IllegalArgumentException("customIndex must not be negative");
        }
        if (dynamicBlas == null || dynamicMaterial == null) {
            return TlasBuildInput.empty(revision, latestObservedSceneRevision, pendingBuild != null);
        }
        return new TlasBuildInput(
                revision,
                latestObservedSceneRevision,
                List.of(new RtAccelerationStructure.TlasInstance(
                        dynamicBlas.deviceAddress(),
                        0.0F,
                        0.0F,
                        0.0F,
                        customIndex
                )),
                List.of(dynamicMaterial),
                pendingBuild != null,
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        return new TlasBuildStats(
                revision,
                latestObservedSceneRevision,
                dynamicBlas == null ? 0 : 1,
                pendingBuild != null,
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    synchronized long revision() {
        return revision;
    }

    synchronized boolean hasPendingBuild() {
        return pendingBuild != null;
    }

    synchronized void releaseRetiredBlasesThrough(long protectedRevision) {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        closeRetiredBlasesThrough(protectedRevision);
    }

    synchronized String summary(String name) {
        return name
                + "{hasDynamicBlas=" + (dynamicBlas != null)
                + ", revision=" + revision
                + ", latestSceneRevision=" + latestObservedSceneRevision
                + ", activeMeshRevision=" + activeMeshRevision
                + ", pendingBuild=" + (pendingBuild != null)
                + ", submittedBuilds=" + submittedBuilds
                + ", completedBuilds=" + completedBuilds
                + ", buildPollsNotReady=" + buildPollsNotReady
                + ", closeWaits=" + closeWaits
                + ", discardedCompletedBuilds=" + discardedCompletedBuilds
                + ", clears=" + clears
                + ", primitiveCount=" + primitiveCount
                + ", faceCount=" + faceCount
                + ", triangleCount=" + triangleCount
                + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                + ", dynamicBlasBytes=" + dynamicBlasBytes
                + ", retiredDynamicBlases=" + retiredDynamicBlases.size()
                + ", retiredDynamicBlasBytes=" + retiredDynamicBlasBytes
                + ", peakRetiredDynamicBlasBytes=" + peakRetiredDynamicBlasBytes
                + ", lastBuildLatencyMillis=" + lastBuildLatencyMillis
                + ", maxBuildLatencyMillis=" + maxBuildLatencyMillis
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = null;
        failure = closePendingBuildCollecting(failure);
        failure = closeCollecting(failure, dynamicBlas);
        dynamicBlas = null;
        dynamicMaterial = null;
        failure = closeAllRetiredBlasesCollecting(failure);
        if (failure != null) {
            throw failure;
        }
    }

    private boolean clearDynamicGeometry(long sceneRevision) {
        replacePendingBuild(null);
        if (dynamicBlas != null) {
            retireDynamicBlas(revision + 1L, dynamicBlas);
            dynamicBlas = null;
            dynamicMaterial = null;
            primitiveCount = 0L;
            faceCount = 0L;
            triangleCount = 0L;
            dynamicBlasBytes = 0L;
            activeMeshRevision = sceneRevision;
            revision++;
            clears++;
            return true;
        } else {
            activeMeshRevision = Math.max(activeMeshRevision, sceneRevision);
            return false;
        }
    }

    private void replacePendingBuild(PendingDynamicBlasBuild replacement) {
        PendingDynamicBlasBuild previous = pendingBuild;
        pendingBuild = replacement;
        if (previous == null) {
            return;
        }
        closeWaits++;
        previous.close();
    }

    private void retireDynamicBlas(long safeAfterRevision, RtAccelerationStructure blas) {
        retiredDynamicBlases.add(new RetiredDynamicBlas(safeAfterRevision, blas));
        retiredDynamicBlasBytes += blas.storageBytes();
        peakRetiredDynamicBlasBytes = Math.max(peakRetiredDynamicBlasBytes, retiredDynamicBlasBytes);
    }

    private void closeRetiredBlasesThrough(long protectedRevision) {
        RuntimeException failure = null;
        Iterator<RetiredDynamicBlas> iterator = retiredDynamicBlases.iterator();
        while (iterator.hasNext()) {
            RetiredDynamicBlas retired = iterator.next();
            if (retired.safeAfterRevision() > protectedRevision) {
                continue;
            }
            failure = closeRetiredBlasCollecting(failure, retired);
            iterator.remove();
        }
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException closePendingBuildCollecting(RuntimeException failure) {
        PendingDynamicBlasBuild pending = pendingBuild;
        pendingBuild = null;
        if (pending == null) {
            return failure;
        }
        closeWaits++;
        try {
            pending.close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        }
    }

    private RuntimeException closeAllRetiredBlasesCollecting(RuntimeException failure) {
        for (RetiredDynamicBlas retired : retiredDynamicBlases) {
            failure = closeRetiredBlasCollecting(failure, retired);
        }
        retiredDynamicBlases.clear();
        return failure;
    }

    private RuntimeException closeRetiredBlasCollecting(RuntimeException failure, RetiredDynamicBlas retired) {
        long storageBytes = retired.accelerationStructure().storageBytes();
        try {
            retired.accelerationStructure().close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        } finally {
            retiredDynamicBlasBytes = Math.max(0L, retiredDynamicBlasBytes - storageBytes);
        }
    }

    private static RuntimeException closeCollecting(RuntimeException failure, AutoCloseable closeable) {
        if (closeable == null) {
            return failure;
        }
        try {
            closeable.close();
            return failure;
        } catch (Exception ex) {
            RuntimeException wrapped = ex instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("failed to close dynamic BLAS resource", ex);
            if (failure == null) {
                return wrapped;
            }
            failure.addSuppressed(wrapped);
            return failure;
        }
    }

    record TlasBuildInput(
            long revision,
            long latestSceneRevision,
            List<RtAccelerationStructure.TlasInstance> instances,
            List<RtSceneMaterialTable.SectionMaterial> materials,
            boolean pendingBuild,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        TlasBuildInput {
            instances = List.copyOf(instances);
            materials = List.copyOf(materials);
            if (revision < 0L) {
                throw new IllegalArgumentException("dynamic TLAS input revision must not be negative");
            }
            if (latestSceneRevision < 0L) {
                throw new IllegalArgumentException("dynamic scene revision must not be negative");
            }
            if (instances.size() != materials.size()) {
                throw new IllegalArgumentException("dynamic TLAS instances and materials must match");
            }
            if (primitiveCount < 0L || faceCount < 0L || triangleCount < 0L) {
                throw new IllegalArgumentException("dynamic TLAS counts must not be negative");
            }
        }

        static TlasBuildInput empty(long revision, long latestSceneRevision, boolean pendingBuild) {
            return new TlasBuildInput(
                    revision,
                    latestSceneRevision,
                    List.of(),
                    List.of(),
                    pendingBuild,
                    0L,
                    0L,
                    0L
            );
        }
    }

    record TlasBuildStats(
            long revision,
            long latestSceneRevision,
            int instances,
            boolean pendingBuild,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        TlasBuildStats {
            if (revision < 0L || latestSceneRevision < 0L) {
                throw new IllegalArgumentException("dynamic stats revisions must not be negative");
            }
            if (instances < 0) {
                throw new IllegalArgumentException("dynamic stats instances must not be negative");
            }
            if (primitiveCount < 0L || faceCount < 0L || triangleCount < 0L) {
                throw new IllegalArgumentException("dynamic stats counts must not be negative");
            }
        }
    }

    private record PendingDynamicBlasBuild(
            RtAccelerationStructure.DynamicBlasBuildSubmission submission,
            RtDynamicTriangleMesh mesh
    ) implements AutoCloseable {
        private PendingDynamicBlasBuild {
            submission = Objects.requireNonNull(submission, "submission");
            mesh = Objects.requireNonNull(mesh, "mesh");
        }

        @Override
        public void close() {
            submission.close();
        }
    }

    private record RetiredDynamicBlas(long safeAfterRevision, RtAccelerationStructure accelerationStructure) {
        private RetiredDynamicBlas {
            if (safeAfterRevision < 0L) {
                throw new IllegalArgumentException("safeAfterRevision must not be negative");
            }
            accelerationStructure = Objects.requireNonNull(accelerationStructure, "accelerationStructure");
        }
    }
}
