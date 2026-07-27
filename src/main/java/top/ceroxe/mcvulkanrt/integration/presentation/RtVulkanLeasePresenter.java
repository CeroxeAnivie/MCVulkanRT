package top.ceroxe.mcvulkanrt.integration.presentation;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** G10 single owner for the validated-lease mailbox, Vulkan session and displayed-frame ledger. */
final class RtVulkanLeasePresenter implements AutoCloseable {
    private static final int MAX_RETAINED_IMPORTED_IMAGES = 8;

    private final Map<Long, RtVulkanImportedImage> importedImages = new LinkedHashMap<>();
    private RtVulkanPresentationSession session;
    private GpuFrameLease queuedLease;
    private long leasesAccepted;
    private long leasesRejectedForReadiness;
    private long queuedLeasesSuperseded;
    private long queuedLeasesRetiredWithoutSubmission;
    private long importsCreated;
    private long importsReused;
    private long gpuSubmissions;
    private long externalSemaphoreReleases;
    private long locallyClosedLeases;
    private long framesPresented;
    private long framesRetiredForPresentFailure;
    private long surfaceBlitMisses;
    private long readinessBlitSkips;
    private long lastFrameSequence = -1L;
    private long lastRenderedSceneRevision = -1L;
    private long lastPresentedNanos;
    private long fpsWindowStartedNanos;
    private int fpsWindowFrames;
    private int rtFramesPerSecond;
    private boolean presentationAwaitingSurface;
    private boolean gpuSharedPathObserved;
    private boolean semanticBlocked = true;
    private RtPresentationFailureCode lastFailureCode = RtPresentationFailureCode.NONE;
    private String lastFailureType = "none";
    private String lastFailureMessage = "none";
    private boolean closed;
    private boolean gateFailed;

    synchronized boolean accept(GpuFrameLease lease) {
        Objects.requireNonNull(lease, "lease");
        if (closed || gateFailed) return false;
        if (semanticBlocked) {
            leasesRejectedForReadiness++;
            return false;
        }
        if (lease.state() != GpuFrameLease.LeaseState.ACTIVE) {
            fail(RtPresentationFailureCode.INVALID_LEASE,
                    new IllegalArgumentException("G10 accepts only active leases"));
            return false;
        }
        Objects.requireNonNull(lease.descriptor(), "lease descriptor");
        if (queuedLease != null) {
            try {
                closeWithoutGpuUse(queuedLease);
                queuedLeasesSuperseded++;
                queuedLeasesRetiredWithoutSubmission++;
            } catch (Throwable failure) {
                fail(RtPresentationFailureCode.CONSUMER_RELEASE_FAILED, failure);
                return false;
            }
        }
        queuedLease = lease;
        leasesAccepted++;
        return true;
    }

    synchronized boolean blit(
            VulkanDevice minecraftDevice,
            long swapchainImage,
            int swapchainFormat,
            int swapchainWidth,
            int swapchainHeight,
            long surfaceAcquireSemaphore,
            long surfacePresentSemaphore
    ) {
        if (closed || gateFailed) return false;
        if (semanticBlocked) {
            readinessBlitSkips++;
            publishHud();
            RtPresentationReporter.periodic(snapshot());
            return false;
        }
        GpuFrameLease presentingLease = null;
        try {
            ensureSession(Objects.requireNonNull(minecraftDevice, "minecraftDevice"));
            session.retireCompleted();
            presentingLease = queuedLease;
            if (presentingLease == null) {
                surfaceBlitMisses++;
                publishHud();
                return false;
            }
            queuedLease = null;
            GpuFrameLease.FrameDescriptor descriptor = presentingLease.descriptor();
            RtVulkanImportedImage imported = importedImages.get(descriptor.resourceId());
            if (imported == null) {
                imported = RtVulkanImportedImage.importLease(
                        minecraftDevice.vkDevice(), presentingLease
                );
                RtVulkanImportedImage collision = importedImages.put(descriptor.resourceId(), imported);
                if (collision != null) {
                    importedImages.put(descriptor.resourceId(), collision);
                    imported.close();
                    throw new IllegalStateException("imported image resource identity collision");
                }
                importsCreated++;
            } else {
                if (!imported.matches(descriptor)) {
                    throw new IllegalStateException(
                            "Provider reused a resourceId with incompatible Vulkan metadata"
                    );
                }
                importsReused++;
            }

            RtVulkanPresentationSession.SubmitOutcome outcome = session.submit(
                    presentingLease, imported, swapchainImage, swapchainFormat,
                    swapchainWidth, swapchainHeight,
                    surfaceAcquireSemaphore, surfacePresentSemaphore
            );
            // The session now owns CPU-fence leases or has already released/closed the external
            // semaphore fast path. The presenter must never touch the transferred lease again.
            presentingLease = null;
            gpuSubmissions++;
            if (outcome == RtVulkanPresentationSession.SubmitOutcome.EXTERNAL_SEMAPHORE) {
                externalSemaphoreReleases++;
            }
            gpuSharedPathObserved = true;
            lastFrameSequence = descriptor.frameSequence();
            lastRenderedSceneRevision = descriptor.renderedSceneRevision();
            presentationAwaitingSurface = true;
            evictUnusedImports();
            publishHud();
            RtPresentationReporter.periodic(snapshot());
            return true;
        } catch (Throwable failure) {
            if (presentingLease != null
                    && presentingLease.state() != GpuFrameLease.LeaseState.CLOSED) {
                try {
                    closeWithoutGpuUse(presentingLease);
                } catch (Throwable cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            fail(classify(failure), failure);
            publishHud();
            return false;
        }
    }

    synchronized void maintenance() {
        if (closed || session == null) return;
        try {
            session.retireCompleted();
            evictUnusedImports();
        } catch (Throwable failure) {
            fail(RtPresentationFailureCode.INTERNAL_ERROR, failure);
        }
        publishHud();
        RtPresentationReporter.periodic(snapshot());
    }

    synchronized void surfacePresented(boolean success) {
        if (!presentationAwaitingSurface) return;
        presentationAwaitingSurface = false;
        if (success) {
            framesPresented++;
            recordPresentedFrame(System.nanoTime());
        } else {
            // Resize/out-of-date is a retired display attempt, not proof of a device failure. The
            // lease was already returned through GPU completion and therefore cannot leak here.
            framesRetiredForPresentFailure++;
        }
        publishHud();
    }

    synchronized void semanticBlocked(boolean blocked) {
        if (blocked && !semanticBlocked && queuedLease != null) {
            try {
                closeWithoutGpuUse(queuedLease);
                queuedLease = null;
                leasesRejectedForReadiness++;
                queuedLeasesRetiredWithoutSubmission++;
            } catch (Throwable failure) {
                fail(RtPresentationFailureCode.CONSUMER_RELEASE_FAILED, failure);
            }
        }
        semanticBlocked = blocked;
        publishHud();
    }

    synchronized RtPresentationGateSnapshot snapshot() {
        long cpuReleases = session == null ? 0L : session.cpuCompletionReleases();
        long sessionClosed = session == null ? 0L : session.sessionLeasesClosed();
        return new RtPresentationGateSnapshot(
                leasesAccepted, leasesRejectedForReadiness, queuedLeasesSuperseded,
                queuedLeasesRetiredWithoutSubmission,
                importsCreated, importsReused,
                gpuSubmissions, externalSemaphoreReleases, cpuReleases,
                locallyClosedLeases + sessionClosed, framesPresented,
                framesRetiredForPresentFailure, surfaceBlitMisses, readinessBlitSkips,
                session == null ? 0L : session.contextWaits(),
                session == null ? 0L : session.contextWaitMaximumNanos(),
                lastFrameSequence, lastRenderedSceneRevision, lastPresentedNanos,
                rtFramesPerSecond, importedImages.size(),
                session == null ? 0 : session.inFlightCount(),
                session == null ? 0 : session.pendingCpuCompletionLeases(),
                queuedLease != null, presentationAwaitingSurface,
                gpuSharedPathObserved, false, lastFailureCode,
                lastFailureType, lastFailureMessage, closed, gateFailed
        );
    }

    private void ensureSession(VulkanDevice device) {
        if (session == null) {
            session = new RtVulkanPresentationSession(device);
        } else if (!session.owns(device)) {
            throw new IllegalStateException("Minecraft Vulkan device changed during G10 lifetime");
        }
    }

    private void recordPresentedFrame(long now) {
        lastPresentedNanos = now;
        if (fpsWindowStartedNanos == 0L) fpsWindowStartedNanos = now;
        fpsWindowFrames++;
        long elapsed = now - fpsWindowStartedNanos;
        if (elapsed >= 1_000_000_000L) {
            rtFramesPerSecond = (int) Math.min(Integer.MAX_VALUE,
                    Math.round(fpsWindowFrames * 1_000_000_000.0D / elapsed));
            fpsWindowStartedNanos = now;
            fpsWindowFrames = 0;
        }
    }

    private void evictUnusedImports() {
        if (importedImages.size() <= MAX_RETAINED_IMPORTED_IMAGES) return;
        Iterator<Map.Entry<Long, RtVulkanImportedImage>> iterator =
                importedImages.entrySet().iterator();
        while (importedImages.size() > MAX_RETAINED_IMPORTED_IMAGES && iterator.hasNext()) {
            RtVulkanImportedImage imported = iterator.next().getValue();
            if (!imported.unused()) continue;
            iterator.remove();
            imported.close();
        }
    }

    private void closeWithoutGpuUse(GpuFrameLease lease) {
        lease.close();
        locallyClosedLeases++;
    }

    private void publishHud() {
        RtSceneTakeoverState state;
        if (gateFailed) state = RtSceneTakeoverState.FAILED;
        else if (semanticBlocked) state = RtSceneTakeoverState.BLOCKED;
        else if (framesPresented != 0L) state = RtSceneTakeoverState.RT_PRESENTING;
        else state = RtSceneTakeoverState.FRAME_SCHEDULED;
        RtTakeoverHud.publishPresentation(state, framesPresented == 0L ? -1 : rtFramesPerSecond);
    }

    private void fail(RtPresentationFailureCode code, Throwable failure) {
        if (gateFailed) return;
        gateFailed = true;
        lastFailureCode = code == null || code == RtPresentationFailureCode.NONE
                ? RtPresentationFailureCode.INTERNAL_ERROR : code;
        lastFailureType = failure == null ? "unknown" : failure.getClass().getName();
        lastFailureMessage = boundedMessage(failure);
        RtPresentationReporter.failure(lastFailureCode, failure);
    }

    private static RtPresentationFailureCode classify(Throwable failure) {
        if (failure instanceof UnsupportedOperationException) {
            return RtPresentationFailureCode.UNSUPPORTED_INTEROP;
        }
        String message = failure == null || failure.getMessage() == null
                ? "" : failure.getMessage();
        if (message.contains("import") || message.contains("memory type")) {
            return RtPresentationFailureCode.IMPORT_FAILED;
        }
        if (message.contains("Submit") || message.contains("submit")) {
            return RtPresentationFailureCode.GPU_SUBMIT_FAILED;
        }
        if (message.contains("device changed")) return RtPresentationFailureCode.DEVICE_CHANGED;
        return RtPresentationFailureCode.INTERNAL_ERROR;
    }

    private static String boundedMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {
            return "none";
        }
        String message = failure.getMessage().replace('\n', ' ').replace('\r', ' ');
        return message.length() <= 192 ? message : message.substring(0, 192);
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        try {
            if (presentationAwaitingSurface) {
                presentationAwaitingSurface = false;
                framesRetiredForPresentFailure++;
            }
            if (queuedLease != null) {
                closeWithoutGpuUse(queuedLease);
                queuedLease = null;
                queuedLeasesRetiredWithoutSubmission++;
            }
            if (session != null) session.close();
            Iterator<Map.Entry<Long, RtVulkanImportedImage>> iterator =
                    importedImages.entrySet().iterator();
            while (iterator.hasNext()) {
                RtVulkanImportedImage imported = iterator.next().getValue();
                imported.close();
                iterator.remove();
            }
            closed = true;
        } catch (RuntimeException failure) {
            fail(RtPresentationFailureCode.CLOSE_TIMEOUT, failure);
            throw failure;
        }
    }
}
