package top.ceroxe.mcvulkanrt.integration.presentation;

import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanConst;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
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
    private GpuTexture historyTexture;
    private VulkanGpuTexture vulkanHistoryTexture;
    private VulkanDevice historyDevice;
    private boolean historyReady;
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
    private long surfaceTargetTransitionFrames;
    private long targetMismatchFrames;
    private long historyTextureCreations;
    private long worldCompositions;
    private long repeatedWorldCompositions;
    private long postWorldPresentationReplays;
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

    synchronized boolean composeWorld(
            GpuDevice gpuDevice,
            VulkanDevice minecraftDevice,
            VulkanGpuTexture mainTarget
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
            Objects.requireNonNull(gpuDevice, "gpuDevice");
            ensureSession(Objects.requireNonNull(minecraftDevice, "minecraftDevice"));
            Objects.requireNonNull(mainTarget, "mainTarget");
            session.retireCompleted();
            boolean surfaceTargetTransition = ensureHistory(
                    gpuDevice, minecraftDevice, mainTarget
            );
            presentingLease = queuedLease;
            boolean freshFrame = presentingLease != null;
            GpuFrameLease.FrameDescriptor descriptor = null;
            if (freshFrame) {
                descriptor = presentingLease.descriptor();
                if (!matchesTarget(
                        descriptor,
                        VulkanConst.toVk(mainTarget.getFormat()),
                        mainTarget.getWidth(0),
                        mainTarget.getHeight(0)
                )) {
                    queuedLease = null;
                    closeWithoutGpuUse(presentingLease);
                    presentingLease = null;
                    descriptor = null;
                    freshFrame = false;
                    if (surfaceTargetTransition) {
                        // A frame rendered for the immediately previous main-target extent/format
                        // is expected during Minecraft's startup/resize transition. It is retired
                        // before GPU use and remains separately observable; only a mismatch against
                        // an already stable target is a presentation-contract failure signal.
                        surfaceTargetTransitionFrames++;
                    } else {
                        targetMismatchFrames++;
                    }
                }
            }
            // A history image is only a latency fallback for a stable display cadence. During
            // world/ camera updates it is stale by definition; copying it over vanilla freezes
            // the visible world and hides the real readiness failure. Keep mainRenderTarget
            // untouched until a fresh RT lease has been submitted for this pass.
            if (!freshFrame) {
                surfaceBlitMisses++;
                publishHud();
                return false;
            }

            if (freshFrame) {
                queuedLease = null;
                RtVulkanImportedImage imported = importedImages.get(descriptor.resourceId());
                if (imported == null) {
                    imported = RtVulkanImportedImage.importLease(
                            minecraftDevice.vkDevice(), presentingLease
                    );
                    RtVulkanImportedImage collision = importedImages.put(
                            descriptor.resourceId(), imported
                    );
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
                        presentingLease,
                        imported,
                        vulkanHistoryTexture.vkImage(),
                        VulkanConst.toVk(vulkanHistoryTexture.getFormat()),
                        vulkanHistoryTexture.getWidth(0),
                        vulkanHistoryTexture.getHeight(0)
                );
                if (outcome == RtVulkanPresentationSession.SubmitOutcome.BUSY) {
                    // No GPU context was available and no ownership transfer occurred. Keep the
                    // exact lease for the next display pass; the existing history image remains
                    // valid and is copied below without blocking the render thread.
                    queuedLease = presentingLease;
                    presentingLease = null;
                    freshFrame = false;
                } else {
                    // The session now owns CPU-fence leases or has already released/closed the
                    // external-semaphore fast path. The presenter must not touch it after transfer.
                    presentingLease = null;
                    gpuSubmissions++;
                    if (outcome == RtVulkanPresentationSession.SubmitOutcome.EXTERNAL_SEMAPHORE) {
                        externalSemaphoreReleases++;
                    }
                    historyReady = true;
                    lastFrameSequence = descriptor.frameSequence();
                    lastRenderedSceneRevision = descriptor.renderedSceneRevision();
                }
            }

            // This copy is appended after LevelRenderer's world commands and before vanilla's
            // hand/screen/UI commands in the same Minecraft submission. The local history image
            // decouples Provider lease turnover from display cadence without CPU readback.
            gpuDevice.createCommandEncoder().copyTextureToTexture(
                    historyTexture,
                    mainTarget,
                    0, 0, 0, 0, 0,
                    mainTarget.getWidth(0), mainTarget.getHeight(0)
            );
            if (presentationAwaitingSurface) {
                // The previous composed frame was never paired with a surface present (normally
                // resize/minimize). It is retired explicitly instead of being counted twice.
                framesRetiredForPresentFailure++;
            }
            worldCompositions++;
            gpuSharedPathObserved = true;
            presentationAwaitingSurface = true;
            evictUnusedImports();
            publishHud();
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

    synchronized void compositionUnavailable(String reason) {
        if (closed || gateFailed) return;
        fail(
                RtPresentationFailureCode.UNSUPPORTED_INTEROP,
                new UnsupportedOperationException(Objects.requireNonNull(reason, "reason"))
        );
        publishHud();
    }

    synchronized void postWorldPresentationReplayed() {
        if (closed || gateFailed) return;
        if (postWorldPresentationReplays >= worldCompositions) {
            fail(
                    RtPresentationFailureCode.INTERNAL_ERROR,
                    new IllegalStateException("post-world presentation replay has no composition owner")
            );
            return;
        }
        postWorldPresentationReplays++;
        RtPresentationReporter.periodic(snapshot());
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
        if (blocked && !semanticBlocked) dropHistory();
        semanticBlocked = blocked;
        publishHud();
    }

    synchronized boolean semanticBlocked() {
        return semanticBlocked;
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
                surfaceTargetTransitionFrames, targetMismatchFrames, historyTextureCreations,
                session == null ? 0L : session.contextWaits(),
                session == null ? 0L : session.contextWaitMaximumNanos(),
                lastFrameSequence, lastRenderedSceneRevision, lastPresentedNanos,
                rtFramesPerSecond, importedImages.size(),
                session == null ? 0 : session.inFlightCount(),
                session == null ? 0 : session.pendingCpuCompletionLeases(),
                queuedLease != null, presentationAwaitingSurface,
                gpuSharedPathObserved, false, lastFailureCode,
                lastFailureType, lastFailureMessage, closed, gateFailed,
                worldCompositions, repeatedWorldCompositions,
                postWorldPresentationReplays, historyReady
        );
    }

    private void ensureSession(VulkanDevice device) {
        if (session == null) {
            session = new RtVulkanPresentationSession(device);
        } else if (!session.owns(device)) {
            throw new IllegalStateException("Minecraft Vulkan device changed during G10 lifetime");
        }
    }

    private boolean ensureHistory(
            GpuDevice gpuDevice,
            VulkanDevice vulkanDevice,
            VulkanGpuTexture mainTarget
    ) {
        boolean matches = vulkanHistoryTexture != null
                && historyDevice == vulkanDevice
                && vulkanHistoryTexture.getWidth(0) == mainTarget.getWidth(0)
                && vulkanHistoryTexture.getHeight(0) == mainTarget.getHeight(0)
                && vulkanHistoryTexture.getFormat() == mainTarget.getFormat();
        if (matches) return false;
        dropHistory();
        GpuTexture created = gpuDevice.createTexture(
                "MCVulkanRT RT World History",
                15,
                mainTarget.getFormat(),
                mainTarget.getWidth(0),
                mainTarget.getHeight(0),
                1,
                1
        );
        if (!(created instanceof VulkanGpuTexture vulkanTexture)) {
            created.close();
            throw new UnsupportedOperationException(
                    "Vulkan backend created a non-Vulkan history texture"
            );
        }
        historyTexture = created;
        vulkanHistoryTexture = vulkanTexture;
        historyDevice = vulkanDevice;
        historyReady = false;
        historyTextureCreations++;
        // VulkanGpuTexture records its UNDEFINED -> GENERAL initialization into Minecraft's
        // shared encoder. Our external-image copy uses a separately submitted command buffer;
        // submit the initialization first so host call order cannot invert the two queues.
        // This path runs only on first cutover and resize, never once per frame.
        vulkanDevice.createCommandEncoder().submit();
        return true;
    }

    private void dropHistory() {
        historyReady = false;
        historyDevice = null;
        vulkanHistoryTexture = null;
        if (historyTexture != null) {
            historyTexture.close();
            historyTexture = null;
        }
        if (presentationAwaitingSurface) {
            presentationAwaitingSurface = false;
            framesRetiredForPresentFailure++;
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

    static boolean matchesTarget(
            GpuFrameLease.FrameDescriptor descriptor,
            int targetFormat,
            int targetWidth,
            int targetHeight
    ) {
        Objects.requireNonNull(descriptor, "descriptor");
        return targetWidth > 0 && targetHeight > 0
                && descriptor.format().value() == targetFormat
                && descriptor.width() == targetWidth
                && descriptor.height() == targetHeight;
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
            dropHistory();
            closed = true;
        } catch (RuntimeException failure) {
            fail(RtPresentationFailureCode.CLOSE_TIMEOUT, failure);
            throw failure;
        }
    }
}
