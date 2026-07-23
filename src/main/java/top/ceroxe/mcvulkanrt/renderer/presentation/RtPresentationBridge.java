package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererCausalityEvidence;
import top.ceroxe.mcvulkanrt.renderer.RtCausalitySink;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.EXTSemaphore;
import org.lwjgl.opengl.EXTSemaphoreWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.MinecraftGpuInteropProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;

/**
 * Render-thread bridge from RTCore CPU readback to Minecraft's 26.2 GPU API.
 *
 * <p>This is intentionally conservative: the bridge is disabled by default and
 * only uses Mojang-owned texture upload and blit primitives. It does not share
 * native Vulkan handles with Minecraft yet, which avoids cross-device lifetime
 * hazards while the renderer replacement path is still being validated.</p>
 */
public final class RtPresentationBridge implements AutoCloseable {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.presentation.enabled";
    public static final String GPU_SHARED_ENABLED_PROPERTY = "mcvulkanrt.presentation.gpuShared.enabled";
    public static final String VERTICAL_FLIP_PROPERTY = "mcvulkanrt.presentation.verticalFlip";
    public static final String SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY =
            "mcvulkanrt.presentation.sharedBlitErrorChecks.enabled";
    public static final long MAX_SHARED_FRAME_SEQUENCE_LAG = 12L;
    private static final int MAX_SHARED_IMPORT_CACHE_ENTRIES = 32;

    private TextureTarget presentationTarget;
    private SharedImport sharedImport;
    private final Deque<SharedImport> sharedImportCache = new ArrayDeque<>();
    private SharedDrawTarget sharedDrawTarget;
    private MainTargetInterop cachedMainTargetInterop;
    private ByteBuffer uploadBuffer;
    private int uploadBufferBytes;
    private long lastUploadedSequence = -1L;
    private long lastPresentedUploadSequence = -1L;
    private long lastSharedSequence = -1L;
    private long calls;
    private long uploads;
    private long blits;
    private long sharedAttempts;
    private long sharedImports;
    private long sharedImportCacheHits;
    private long sharedImportCacheMisses;
    private long sharedImportCacheEvictions;
    private long sharedBlits;
    private long sameDeviceVulkanCopies;
    private long sharedCachedBlits;
    private long heldBlits;
    private long visualHeldBlits;
    private long visualHeldStaleBlits;
    private long sharedSemaphoreWaits;
    private long sharedSemaphoreWaitSkippedAlreadySatisfied;
    private long sharedSemaphoreWaitSkippedFenceSatisfied;
    private long sharedSemaphoreWaitFailures;
    private long sharedScissorClipsAvoided;
    private long sharedSkippedDisabled;
    private long sharedSkippedUnavailable;
    private long sharedFailures;
    private long sharedLaggedFramesPresented;
    private long sharedRejectedStaleFrames;
    private long sharedRejectedMissingSemaphores;
    private long lastExpectedFrameStateSequence = -1L;
    private long lastSharedWaitedSequence = -1L;
    private long skippedDisabled;
    private long skippedWrongThread;
    private long skippedMissingTarget;
    private long skippedMissingSnapshot;
    private long skippedStaleSnapshot;
    private long failures;
    private long lastUploadMillis;
    private long maxUploadMillis;
    private long totalUploadMillis;
    private long lastBlitMillis;
    private long maxBlitMillis;
    private long totalBlitMillis;
    private long firstPresentedNanos;
    private long lastPresentedNanos;
    private int lastSharedSourceWidth;
    private int lastSharedSourceHeight;
    private int lastSharedTargetWidth;
    private int lastSharedTargetHeight;
    private String lastFailure = "";
    private String lastSharedFailure = "";
    private String lastSharedLag = "";
    private String lastSharedSemaphoreWaitFailure = "";
    private final StageTiming presentTiming = new StageTiming("present");
    private final StageTiming cpuUploadTiming = new StageTiming("cpuUpload");
    private final StageTiming blitTiming = new StageTiming("blit");
    private final StageTiming sharedTotalTiming = new StageTiming("sharedTotal");
    private final StageTiming sharedExportTiming = new StageTiming("sharedExport");
    private final StageTiming sharedImportTiming = new StageTiming("sharedImport");
    private final StageTiming sharedDrawTargetTiming = new StageTiming("sharedDrawTarget");
    private final StageTiming sharedSemaphoreWaitTiming = new StageTiming("sharedWait");
    private final StageTiming sharedBlitTiming = new StageTiming("sharedBlit");

    public boolean hasPresentedFrame() {
        return blits > 0L;
    }

    public long blitCount() {
        return blits;
    }

    public long failureCount() {
        return failures
                + sharedFailures
                + sharedRejectedStaleFrames
                + sharedRejectedMissingSemaphores;
    }

    /**
     * Publishes fresh visual progress from either presentation backend.
     * Same-device Vulkan copies bypass this bridge's GL blit path, so the
     * renderer calls this only after their copy and source acknowledgement
     * succeed. Sequence de-duplication keeps both paths under one authority.
     */
    public boolean stageFreshVisualPresentation(long frameStateSequence) {
        return VulkanSurfaceFrameTransaction.stageFreshVisualSequence(frameStateSequence);
    }

    public boolean present(RenderTarget mainTarget, RtFrameSnapshot snapshot) {
        return present(mainTarget, snapshot, null);
    }

    public boolean present(RenderTarget mainTarget, RtFrameSnapshot snapshot, RtCore rtCore) {
        return present(mainTarget, snapshot, rtCore, snapshot == null ? -1L : snapshot.frameStateSequence());
    }

    public boolean present(
            RenderTarget mainTarget,
            RtFrameSnapshot snapshot,
            RtCore rtCore,
            long expectedFrameStateSequence
    ) {
        return present(mainTarget, snapshot, rtCore, expectedFrameStateSequence, false);
    }

    /**
     * Presents a completed shared image once the renderer-owned foreground epoch
     * has proved its section coverage. CPU frame counters are scheduling facts,
     * not GPU front-buffer ownership; a compatible epoch therefore supersedes
     * the arbitrary CPU sequence lag check for this one presentation attempt.
     */
    public boolean present(
            RenderTarget mainTarget,
            RtFrameSnapshot snapshot,
            RtCore rtCore,
            long expectedFrameStateSequence,
            boolean foregroundEpochCompatible
    ) {
        return present(
                mainTarget,
                snapshot,
                rtCore,
                expectedFrameStateSequence,
                foregroundEpochCompatible,
                -1L
        );
    }

    public boolean present(
            RenderTarget mainTarget,
            RtFrameSnapshot snapshot,
            RtCore rtCore,
            long expectedFrameStateSequence,
            boolean foregroundEpochCompatible,
            long requiredSharedFrameSequence
    ) {
        long presentStart = System.nanoTime();
        calls++;
        try {
            if (!enabled()) {
                skippedDisabled++;
                return false;
            }
            if (!RenderSystem.isOnRenderThread()) {
                skippedWrongThread++;
                return false;
            }
            if (mainTarget == null || mainTarget.getColorTextureView() == null) {
                skippedMissingTarget++;
                return false;
            }
            if (tryPresentShared(
                    mainTarget,
                    snapshot,
                    rtCore,
                    expectedFrameStateSequence,
                    foregroundEpochCompatible,
                    requiredSharedFrameSequence
            )) {
                return true;
            }
            if (snapshot == null) {
                skippedMissingSnapshot++;
                return false;
            }
            if (!cpuReadbackSnapshotPresentable(snapshot.frameStateSequence(), expectedFrameStateSequence)) {
                skippedStaleSnapshot++;
                return false;
            }
            ensureTarget(snapshot.width(), snapshot.height());
            boolean freshUpload = lastUploadedSequence != snapshot.frameStateSequence();
            if (freshUpload) {
                uploadSnapshot(snapshot);
            } else {
                skippedStaleSnapshot++;
            }
            long blitStart = System.nanoTime();
            presentationTarget.blitAndBlendToTexture(mainTarget.getColorTextureView(), mainTarget.getDepthTextureView());
            recordBlitTelemetry(System.nanoTime() - blitStart);
            blits++;
            lastPresentedUploadSequence = snapshot.frameStateSequence();
            recordCommittedFrontBuffer();
            recordPresentedFrame();
            if (freshUpload) {
                stageFreshVisualPresentation(snapshot.frameStateSequence());
            }
            return true;
        } catch (RuntimeException | LinkageError ex) {
            failures++;
            lastFailure = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            destroyRenderThreadResources();
            return false;
        } finally {
            presentTiming.record(System.nanoTime() - presentStart);
        }
    }

    public boolean presentLastFrame(RenderTarget mainTarget, RtCore rtCore, long expectedFrameStateSequence) {
        long presentStart = System.nanoTime();
        calls++;
        try {
            if (!enabled()) {
                skippedDisabled++;
                return false;
            }
            if (!RenderSystem.isOnRenderThread()) {
                skippedWrongThread++;
                return false;
            }
            if (mainTarget == null || mainTarget.getColorTextureView() == null) {
                skippedMissingTarget++;
                return false;
            }
            if (rtCore != null && tryPresentCachedSharedFrame(
                    mainTarget,
                    rtCore,
                    expectedFrameStateSequence,
                    CachedSharedPresentationMode.HELD_FRESH
            )) {
                heldBlits++;
                return true;
            }
            if (presentationTarget == null || lastPresentedUploadSequence < 0L) {
                skippedMissingSnapshot++;
                return false;
            }
            if (!heldCpuReadbackBlitAvailable(lastPresentedUploadSequence, true, expectedFrameStateSequence)) {
                skippedStaleSnapshot++;
                return false;
            }
            long blitStart = System.nanoTime();
            presentationTarget.blitAndBlendToTexture(mainTarget.getColorTextureView(), mainTarget.getDepthTextureView());
            recordBlitTelemetry(System.nanoTime() - blitStart);
            blits++;
            heldBlits++;
            recordPresentedFrame();
            return true;
        } catch (RuntimeException | LinkageError ex) {
            failures++;
            lastFailure = "presentLastFrame:" + ex.getClass().getSimpleName() + ": " + ex.getMessage();
            destroyRenderThreadResources();
            return false;
        } finally {
            presentTiming.record(System.nanoTime() - presentStart);
        }
    }

    public boolean presentVisualHoldFrame(RenderTarget mainTarget, RtCore rtCore, long expectedFrameStateSequence) {
        long presentStart = System.nanoTime();
        calls++;
        try {
            if (!enabled()) {
                skippedDisabled++;
                return false;
            }
            if (!RenderSystem.isOnRenderThread()) {
                skippedWrongThread++;
                return false;
            }
            if (mainTarget == null || mainTarget.getColorTextureView() == null) {
                skippedMissingTarget++;
                return false;
            }
            if (rtCore != null && tryPresentCachedSharedFrame(
                    mainTarget,
                    rtCore,
                    expectedFrameStateSequence,
                    CachedSharedPresentationMode.HELD_VISUAL_ONLY
            )) {
                heldBlits++;
                visualHeldBlits++;
                recordVisualHoldStaleness(lastSharedSequence, expectedFrameStateSequence);
                return true;
            }
            if (presentationTarget == null || lastPresentedUploadSequence < 0L) {
                skippedMissingSnapshot++;
                return false;
            }
            if (!visualHeldCpuReadbackBlitAvailable(lastPresentedUploadSequence, true, expectedFrameStateSequence)) {
                skippedStaleSnapshot++;
                return false;
            }
            long blitStart = System.nanoTime();
            presentationTarget.blitAndBlendToTexture(mainTarget.getColorTextureView(), mainTarget.getDepthTextureView());
            recordBlitTelemetry(System.nanoTime() - blitStart);
            blits++;
            heldBlits++;
            visualHeldBlits++;
            recordVisualHoldStaleness(lastPresentedUploadSequence, expectedFrameStateSequence);
            recordPresentedFrame();
            return true;
        } catch (RuntimeException | LinkageError ex) {
            failures++;
            lastFailure = "presentVisualHoldFrame:" + ex.getClass().getSimpleName() + ": " + ex.getMessage();
            destroyRenderThreadResources();
            return false;
        } finally {
            presentTiming.record(System.nanoTime() - presentStart);
        }
    }

    public PresentationSummary summary() {
        VulkanSurfaceFrameTransaction.WsiVisualProgressSnapshot wsiVisualProgress =
                VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot();
        VisualPresentedFrameRate.Snapshot visualRate = wsiVisualProgress.frameRate();
        return new PresentationSummary(
                enabled(),
                verticalFlipEnabled(),
                calls,
                uploads,
                blits,
                gpuSharedEnabled(),
                sharedAttempts,
                sharedImports,
                sharedImportCacheHits,
                sharedImportCacheMisses,
                sharedImportCacheEvictions,
                sharedImportCache.size(),
                sharedBlits,
                sameDeviceVulkanCopies,
                sharedCachedBlits,
                heldBlits,
                visualHeldBlits,
                visualHeldStaleBlits,
                sharedSemaphoreWaits,
                sharedSemaphoreWaitSkippedAlreadySatisfied,
                sharedSemaphoreWaitSkippedFenceSatisfied,
                sharedSemaphoreWaitFailures,
                sharedScissorClipsAvoided,
                lastSharedWaitedSequence,
                sharedSkippedDisabled,
                sharedSkippedUnavailable,
                sharedFailures,
                sharedLaggedFramesPresented,
                sharedRejectedStaleFrames,
                sharedRejectedMissingSemaphores,
                lastSharedSequence,
                lastExpectedFrameStateSequence,
                lastSharedSourceWidth,
                lastSharedSourceHeight,
                lastSharedTargetWidth,
                lastSharedTargetHeight,
                skippedDisabled,
                skippedWrongThread,
                skippedMissingTarget,
                skippedMissingSnapshot,
                skippedStaleSnapshot,
                failures,
                lastUploadedSequence,
                presentationTarget == null ? 0 : presentationTarget.width,
                presentationTarget == null ? 0 : presentationTarget.height,
                uploadBufferBytes,
                lastUploadMillis,
                maxUploadMillis,
                averageMillis(totalUploadMillis, uploads),
                lastBlitMillis,
                maxBlitMillis,
                averageMillis(totalBlitMillis, blits),
                fpsString(presentationFpsTenths()),
                fpsString(visualRate.fps200msTenths()),
                fpsString(visualRate.fps1sTenths()),
                fpsString(visualRate.low250msTenths()),
                visualRate.currentStallNanos() / 1_000_000L,
                visualRate.maxStallNanos() / 1_000_000L,
                wsiVisualProgress.queuedVisualSequences(),
                wsiVisualProgress.confirmedVisualSequences(),
                visualRate.uniquePresentations(),
                visualRate.ignoredNonProgressPresentations(),
                visualRate.lastUniqueSequence(),
                lastFailure,
                lastSharedFailure,
                lastSharedLag,
                lastSharedSemaphoreWaitFailure,
                presentTiming.snapshot(),
                cpuUploadTiming.snapshot(),
                blitTiming.snapshot(),
                sharedTotalTiming.snapshot(),
                sharedExportTiming.snapshot(),
                sharedImportTiming.snapshot(),
                sharedDrawTargetTiming.snapshot(),
                sharedSemaphoreWaitTiming.snapshot(),
                sharedBlitTiming.snapshot()
        );
    }

    @Override
    public void close() {
        if (RenderSystem.isOnRenderThread()) {
            destroyRenderThreadResources();
        }
        if (uploadBuffer != null) {
            MemoryUtil.memFree(uploadBuffer);
            uploadBuffer = null;
            uploadBufferBytes = 0;
        }
    }

    public static boolean enabled() {
        return Boolean.getBoolean(ENABLED_PROPERTY)
                || RendererCore.renderReplacementEnabled();
    }

    public static boolean gpuSharedEnabled() {
        return gpuSharedEnabled(RendererCore.renderReplacementEnabled());
    }

    public static boolean gpuSharedEnabled(boolean renderReplacementEnabled) {
        String configured = System.getProperty(GPU_SHARED_ENABLED_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return renderReplacementEnabled;
        }
        return "true".equalsIgnoreCase(configured);
    }

    static boolean verticalFlipEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(VERTICAL_FLIP_PROPERTY, "true"));
    }

    static void copySnapshotToBuffer(RtFrameSnapshot snapshot, ByteBuffer destination) {
        copySnapshotToBuffer(snapshot, destination, verticalFlipEnabled());
    }

    static void copySnapshotToBuffer(RtFrameSnapshot snapshot, ByteBuffer destination, boolean flipVertically) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(destination, "destination");
        int requiredBytes = requiredUploadBytes(snapshot.width(), snapshot.height());
        if (destination.capacity() < requiredBytes) {
            throw new IllegalArgumentException(
                    "destination buffer is too small: required=" + requiredBytes + ", capacity=" + destination.capacity()
            );
        }
        destination.clear();
        snapshot.copyRgba8RowsTo(destination, flipVertically);
        destination.flip();
    }

    static int requiredUploadBytes(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("presentation dimensions must be positive");
        }
        long bytes = (long) width * height * Integer.BYTES;
        if (bytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("presentation frame is too large: " + width + "x" + height);
        }
        return (int) bytes;
    }

    private void ensureTarget(int width, int height) {
        if (presentationTarget != null && presentationTarget.width == width && presentationTarget.height == height) {
            return;
        }
        destroyRenderThreadResources();
        presentationTarget = new TextureTarget("MCVulkanRT presentation", width, height, false, GpuFormat.RGBA8_UNORM);
        lastUploadedSequence = -1L;
    }

    private void uploadSnapshot(RtFrameSnapshot snapshot) {
        long uploadStart = System.nanoTime();
        ensureUploadBuffer(requiredUploadBytes(snapshot.width(), snapshot.height()));
        copySnapshotToBuffer(snapshot, uploadBuffer);
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(
                presentationTarget.getColorTexture(),
                uploadBuffer,
                0,
                0,
                0,
                0,
                snapshot.width(),
                snapshot.height()
        );
        recordUploadTelemetry(System.nanoTime() - uploadStart);
        lastUploadedSequence = snapshot.frameStateSequence();
        uploads++;
    }

    private boolean tryPresentShared(
            RenderTarget mainTarget,
            RtFrameSnapshot snapshot,
            RtCore rtCore,
            long expectedFrameStateSequence,
            boolean foregroundEpochCompatible,
            long requiredSharedFrameSequence
    ) {
        if (!gpuSharedEnabled()) {
            sharedSkippedDisabled++;
            return false;
        }
        if (rtCore == null) {
            sharedSkippedUnavailable++;
            return false;
        }
        sharedAttempts++;
        lastExpectedFrameStateSequence = expectedFrameStateSequence;

        long sharedStart = System.nanoTime();
        try {
            if (!foregroundEpochCompatible && tryPresentCachedSharedFrame(
                    mainTarget,
                    rtCore,
                    snapshot == null ? expectedFrameStateSequence : snapshot.frameStateSequence(),
                    CachedSharedPresentationMode.FRESH_CURRENT
            )) {
                return true;
            }

            RtCore.SharedFrameImage sharedImage;
            long exportStart = System.nanoTime();
            try {
                sharedImage = requiredSharedFrameSequence >= 0L
                        ? rtCore.exportSharedFrameImage(requiredSharedFrameSequence)
                        : rtCore.exportLatestSharedFrameImage();
            } finally {
                sharedExportTiming.record(System.nanoTime() - exportStart);
            }
            if (sharedImage == null) {
                sharedSkippedUnavailable++;
                return false;
            }
            RtFirstFrontCausalityRecorder.recordFrame(
                    "sharedFrameExported",
                    sharedImage.frameStateSequence(),
                    "required=" + requiredSharedFrameSequence
            );
            RtSceneCausalityRecorder.recordFrame(
                    RtSceneCausalityRecorder.SHARED_EXPORTED,
                    sharedImage.frameStateSequence(),
                    expectedFrameStateSequence,
                    requiredSharedFrameSequence,
                    foregroundEpochCompatible ? 1 : 0
            );
            RtSceneCausalityRecorder.recordFrameCausality(
                    RtSceneCausalityRecorder.SHARED_EXPORTED,
                    sharedImage.causality(),
                    new RendererCausalityEvidence(
                            expectedFrameStateSequence,
                            requiredSharedFrameSequence,
                            foregroundEpochCompatible
                                    ? RtCausalitySink.Reason.NONE
                                    : RtCausalitySink.Reason.VISUAL_GATE
                    )
            );
            if (!sharedFramePresentable(
                    sharedImage.frameStateSequence(),
                    expectedFrameStateSequence,
                    foregroundEpochCompatible
            )) {
                try (sharedImage) {
                    sharedRejectedStaleFrames++;
                    lastSharedFailure =
                            nonPresentableSharedFrameReason(sharedImage.frameStateSequence(), expectedFrameStateSequence);
                    return false;
                }
            }
            if (!foregroundEpochCompatible) {
                recordSharedLagIfNeeded(sharedImage.frameStateSequence(), expectedFrameStateSequence);
            }
            if (snapshot != null && sharedImage.frameStateSequence() != snapshot.frameStateSequence()) {
                try (sharedImage) {
                    sharedSkippedUnavailable++;
                    return false;
                }
            }
            try (sharedImage) {
                long sameDeviceStart = System.nanoTime();
                MinecraftVulkanSharedImagePresenter.Result sameDevice =
                        MinecraftVulkanSharedImagePresenter.present(mainTarget, sharedImage, rtCore);
                if (sameDevice.outcome() == MinecraftVulkanSharedImagePresenter.Outcome.PRESENTED) {
                    RtSharedPresentationFlightRecorder.record(
                            sharedImage.frameStateSequence(),
                            expectedFrameStateSequence,
                            requiredSharedFrameSequence,
                            foregroundEpochCompatible,
                            sharedImage.width(),
                            sharedImage.height(),
                            rtCore.sceneReadiness()
                    );
                    recordSharedBlitTelemetry(System.nanoTime() - sameDeviceStart);
                    sameDeviceVulkanCopies++;
                    sharedSemaphoreWaitSkippedFenceSatisfied++;
                    lastSharedWaitedSequence = sharedImage.frameStateSequence();
                    lastSharedSourceWidth = sharedImage.width();
                    lastSharedSourceHeight = sharedImage.height();
                    lastSharedTargetWidth = sameDevice.targetWidth();
                    lastSharedTargetHeight = sameDevice.targetHeight();
                    completeSharedPresentation(
                            sharedImage,
                            sameDevice.targetWidth(),
                            sameDevice.targetHeight()
                    );
                    if (sameDeviceVulkanCopies <= 4L || sameDeviceVulkanCopies % 128L == 0L) {
                        MCVulkanRT.LOGGER.info(
                                "rt same-device presentation copy: ordinal={}, sequence={}, source={}x{}, "
                                        + "target={}x{}, sourceLayout={}, mainTargetToSwapchainOwnsFinalYFlip=true",
                                sameDeviceVulkanCopies,
                                sharedImage.frameStateSequence(),
                                sharedImage.width(),
                                sharedImage.height(),
                                sameDevice.targetWidth(),
                                sameDevice.targetHeight(),
                                sharedImage.vulkanImageLayout()
                        );
                    }
                    return true;
                }
                if (sameDevice.outcome() == MinecraftVulkanSharedImagePresenter.Outcome.FAILED) {
                    sharedFailures++;
                    lastSharedFailure = "sameDeviceVulkan:" + sameDevice.reason();
                    return false;
                }

                MainTargetInterop targetInfo = cachedMainTargetInterop(mainTarget);
                long mainColorTexture = targetInfo.colorTextureHandle();
                if (!targetInfo.openGlExternalMemoryCandidate() || mainColorTexture == 0L) {
                    sharedSkippedUnavailable++;
                    lastSharedFailure = "mainOpenGlTextureUnavailable";
                    return false;
                }
                return importAndBlitSharedImage(
                        sharedImage,
                        checkedGlTextureName(mainColorTexture),
                        mainTarget.width,
                        mainTarget.height,
                        rtCore
                );
            }
        } catch (RuntimeException | LinkageError ex) {
            sharedFailures++;
            lastSharedFailure = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            return false;
        } finally {
            sharedTotalTiming.record(System.nanoTime() - sharedStart);
        }
    }

    private boolean importAndBlitSharedImage(
            RtCore.SharedFrameImage sharedImage,
            int mainColorTexture,
            int mainWidth,
            int mainHeight,
            RtCore rtCore
    ) {
        Objects.requireNonNull(rtCore, "rtCore");
        if (GL.getCapabilities() == null
                || !GL.getCapabilities().GL_EXT_memory_object
                || !GL.getCapabilities().GL_EXT_memory_object_win32) {
            sharedSkippedUnavailable++;
            lastSharedFailure = "requiredOpenGlExternalMemoryExtensionsUnavailable";
            return false;
        }

        SharedImport importState;
        long importStart = System.nanoTime();
        try {
            importState = ensureSharedImport(sharedImage);
        } finally {
            sharedImportTiming.record(System.nanoTime() - importStart);
        }
        if (importState == null) {
            return false;
        }
        SharedDrawTarget drawTarget;
        long drawTargetStart = System.nanoTime();
        try {
            drawTarget = ensureSharedDrawTarget(mainColorTexture, mainWidth, mainHeight);
        } finally {
            sharedDrawTargetTiming.record(System.nanoTime() - drawTargetStart);
        }
        if (drawTarget == null) {
            return false;
        }
        lastSharedSourceWidth = sharedImage.width();
        lastSharedSourceHeight = sharedImage.height();
        lastSharedTargetWidth = mainWidth;
        lastSharedTargetHeight = mainHeight;
        boolean sharedFrameReady;
        long waitStart = System.nanoTime();
        try {
            sharedFrameReady = waitForSharedFrameIfNeeded(sharedImage, importState.texture);
        } finally {
            sharedSemaphoreWaitTiming.record(System.nanoTime() - waitStart);
        }
        if (!sharedFrameReady) {
            return false;
        }

        long blitStart = System.nanoTime();
        blitSharedImageWithoutInheritedScissor(
                importState,
                drawTarget.framebuffer,
                sharedImage.width(),
                sharedImage.height(),
                mainWidth,
                mainHeight
        );
        recordSharedBlitTelemetry(System.nanoTime() - blitStart);
        if (shouldCheckSharedBlitError(sharedBlits + 1L)) {
            int blitError = GL11C.glGetError();
            if (blitError != GL11C.GL_NO_ERROR) {
                return failShared("glBlitNamedFramebufferFailed", blitError);
            }
        }
        if (!rtCore.acknowledgeSharedFramePresented(
                sharedImage.frameStateSequence(),
                sharedImage.vulkanImage()
        )) {
            sharedFailures++;
            lastSharedFailure = "sharedFramePresentationAcknowledgementRejected:seq="
                    + sharedImage.frameStateSequence()
                    + ", image=0x" + Long.toHexString(sharedImage.vulkanImage());
            return false;
        }
        completeSharedPresentation(sharedImage, mainWidth, mainHeight);
        return true;
    }

    private void completeSharedPresentation(
            RtCore.SharedFrameImage sharedImage,
            int targetWidth,
            int targetHeight
    ) {
        sharedBlits++;
        blits++;
        lastSharedSequence = sharedImage.frameStateSequence();
        RtFirstFrontCausalityRecorder.recordFrame(
                "sharedFramePresented",
                sharedImage.frameStateSequence(),
                "target=" + targetWidth + 'x' + targetHeight
        );
        RtSceneCausalityRecorder.recordFrame(
                RtSceneCausalityRecorder.SHARED_PRESENTED,
                sharedImage.frameStateSequence(),
                lastExpectedFrameStateSequence,
                ((long) targetWidth << 32) | (targetHeight & 0xffffffffL),
                0
        );
        RtSceneCausalityRecorder.recordPresent(
                sharedImage.causality(),
                sharedImage.frameStateSequence(),
                sharedImage.vulkanImage(),
                RtSceneCausalityRecorder.REASON_NONE
        );
        recordCommittedFrontBuffer();
        recordPresentedFrame();
        if (sharedBlits <= 4L || sharedBlits % 128L == 0L) {
            MCVulkanRT.LOGGER.info("rt gpu shared presentation frame ready: {}", summary().asLogFragment());
        }
    }

    private boolean tryPresentCachedSharedFrame(
            RenderTarget mainTarget,
            RtCore rtCore,
            long expectedFrameStateSequence,
            CachedSharedPresentationMode mode
    ) {
        long latestSharedSequence = rtCore.latestSharedFrameSequence();
        if (mainTarget.getColorTexture() instanceof com.mojang.blaze3d.vulkan.VulkanGpuTexture) {
            long reusableSequence = mode == CachedSharedPresentationMode.FRESH_CURRENT
                    ? latestSharedSequence
                    : lastSharedSequence;
            boolean reusable = switch (mode) {
                case FRESH_CURRENT -> cachedSharedBlitAvailable(
                        latestSharedSequence,
                        lastSharedSequence,
                        true,
                        expectedFrameStateSequence
                );
                case HELD_FRESH -> heldSharedBlitAvailable(
                        lastSharedSequence,
                        true,
                        lastSharedSequence,
                        expectedFrameStateSequence
                );
                case HELD_VISUAL_ONLY -> visualHeldSharedBlitAvailable(
                        lastSharedSequence,
                        true,
                        lastSharedSequence,
                        expectedFrameStateSequence
                );
            };
            if (!reusable) {
                return false;
            }
            try (RtCore.SharedFrameImage sharedImage = rtCore.exportSharedFrameImage(reusableSequence)) {
                if (sharedImage == null) {
                    sharedSkippedUnavailable++;
                    lastSharedFailure = "sameDeviceVulkan:reusableSharedFrameUnavailable";
                    return false;
                }
                long sameDeviceStart = System.nanoTime();
                MinecraftVulkanSharedImagePresenter.Result sameDevice =
                        MinecraftVulkanSharedImagePresenter.present(mainTarget, sharedImage, rtCore);
                if (sameDevice.outcome() != MinecraftVulkanSharedImagePresenter.Outcome.PRESENTED) {
                    sharedFailures++;
                    lastSharedFailure = "sameDeviceVulkan:" + sameDevice.reason();
                    return false;
                }
                RtSharedPresentationFlightRecorder.record(
                        sharedImage.frameStateSequence(),
                        expectedFrameStateSequence,
                        reusableSequence,
                        false,
                        sharedImage.width(),
                        sharedImage.height(),
                        rtCore.sceneReadiness()
                );
                recordSharedBlitTelemetry(System.nanoTime() - sameDeviceStart);
                sameDeviceVulkanCopies++;
                sharedCachedBlits++;
                sharedBlits++;
                blits++;
                sharedSemaphoreWaitSkippedFenceSatisfied++;
                lastSharedWaitedSequence = sharedImage.frameStateSequence();
                lastSharedSourceWidth = sharedImage.width();
                lastSharedSourceHeight = sharedImage.height();
                lastSharedTargetWidth = sameDevice.targetWidth();
                lastSharedTargetHeight = sameDevice.targetHeight();
                recordPresentedFrame();
                return true;
            }
        }
        if (!cachedSharedFrameAvailable(mode, latestSharedSequence, expectedFrameStateSequence)) {
            return false;
        }

        try {
            long presentedSequence = mode == CachedSharedPresentationMode.FRESH_CURRENT
                    ? latestSharedSequence
                    : lastSharedSequence;
            if (mode != CachedSharedPresentationMode.HELD_VISUAL_ONLY) {
                recordSharedLagIfNeeded(presentedSequence, expectedFrameStateSequence);
            }
            MainTargetInterop targetInfo = cachedMainTargetInterop(mainTarget);
            long mainColorTexture = targetInfo.colorTextureHandle();
            if (!targetInfo.openGlExternalMemoryCandidate() || mainColorTexture == 0L) {
                return false;
            }
            SharedDrawTarget drawTarget = ensureSharedDrawTarget(
                    checkedGlTextureName(mainColorTexture),
                    mainTarget.width,
                    mainTarget.height
            );
            if (drawTarget == null) {
                return false;
            }

            sharedSemaphoreWaitSkippedAlreadySatisfied++;
            lastSharedWaitedSequence = presentedSequence;
            lastSharedSourceWidth = sharedImport.width;
            lastSharedSourceHeight = sharedImport.height;
            lastSharedTargetWidth = mainTarget.width;
            lastSharedTargetHeight = mainTarget.height;

            long blitStart = System.nanoTime();
            blitSharedImageWithoutInheritedScissor(
                    sharedImport,
                    drawTarget.framebuffer,
                    sharedImport.width,
                    sharedImport.height,
                    mainTarget.width,
                    mainTarget.height
            );
            recordSharedBlitTelemetry(System.nanoTime() - blitStart);
            if (shouldCheckSharedBlitError(sharedBlits + 1L)) {
                int blitError = GL11C.glGetError();
                if (blitError != GL11C.GL_NO_ERROR) {
                    return failShared("cachedSharedBlitFailed", blitError);
                }
            }
            sharedCachedBlits++;
            sharedBlits++;
            blits++;
            recordPresentedFrame();
            return true;
        } catch (RuntimeException | LinkageError ex) {
            sharedFailures++;
            lastSharedFailure = "cachedSharedBlit:" + ex.getClass().getSimpleName() + ": " + ex.getMessage();
            return false;
        }
    }

    private boolean cachedSharedFrameAvailable(
            CachedSharedPresentationMode mode,
            long latestSharedSequence,
            long expectedFrameStateSequence
    ) {
        long importedFrameSequence = sharedImport == null ? -1L : sharedImport.frameStateSequence();
        return switch (mode) {
            case FRESH_CURRENT -> cachedSharedBlitAvailable(
                    latestSharedSequence,
                    lastSharedSequence,
                    sharedImport != null,
                    expectedFrameStateSequence
            );
            case HELD_FRESH -> heldSharedBlitAvailable(
                    lastSharedSequence,
                    sharedImport != null,
                    importedFrameSequence,
                    expectedFrameStateSequence
            );
            case HELD_VISUAL_ONLY -> visualHeldSharedBlitAvailable(
                    lastSharedSequence,
                    sharedImport != null,
                    importedFrameSequence,
                    expectedFrameStateSequence
            );
        };
    }

    private MainTargetInterop cachedMainTargetInterop(RenderTarget mainTarget) {
        GpuTexture colorTexture = mainTarget.getColorTexture();
        GpuTextureView colorTextureView = mainTarget.getColorTextureView();
        MainTargetInterop cached = cachedMainTargetInterop;
        if (cached != null && cached.matches(mainTarget, colorTexture, colorTextureView, mainTarget.width, mainTarget.height)) {
            return cached;
        }

        MinecraftGpuInteropProbe.Result targetInfo = MinecraftGpuInteropProbe.capture(mainTarget);
        MainTargetInterop resolved = new MainTargetInterop(
                mainTarget,
                colorTexture,
                colorTextureView,
                mainTarget.width,
                mainTarget.height,
                targetInfo.presentationPath().openGlExternalMemoryCandidate(),
                targetInfo.renderTarget().colorTexture().nativeHandle()
        );
        cachedMainTargetInterop = resolved;
        return resolved;
    }

    private SharedDrawTarget ensureSharedDrawTarget(int mainColorTexture, int mainWidth, int mainHeight) {
        if (sharedDrawTarget != null && sharedDrawTarget.matches(mainColorTexture, mainWidth, mainHeight)) {
            return sharedDrawTarget;
        }
        closeSharedDrawTarget();

        int drawFramebuffer = 0;
        try {
            drawFramebuffer = GL45C.glCreateFramebuffers();
            if (drawFramebuffer == 0) {
                failShared("glCreateDrawFramebufferReturnedZero", GL11C.glGetError());
                return null;
            }
            GL45C.glNamedFramebufferTexture(drawFramebuffer, GL30C.GL_COLOR_ATTACHMENT0, mainColorTexture, 0);
            GL45C.glNamedFramebufferDrawBuffer(drawFramebuffer, GL30C.GL_COLOR_ATTACHMENT0);
            int drawStatus = GL45C.glCheckNamedFramebufferStatus(drawFramebuffer, GL30C.GL_DRAW_FRAMEBUFFER);
            if (drawStatus != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                failShared("sharedDrawFramebufferIncomplete:0x" + Integer.toHexString(drawStatus), GL11C.glGetError());
                return null;
            }
            sharedDrawTarget = new SharedDrawTarget(mainColorTexture, mainWidth, mainHeight, drawFramebuffer);
            drawFramebuffer = 0;
            return sharedDrawTarget;
        } finally {
            if (drawFramebuffer != 0) {
                GL30C.glDeleteFramebuffers(drawFramebuffer);
            }
        }
    }

    private void blitSharedImageWithoutInheritedScissor(
            SharedImport importState,
            int drawFramebuffer,
            int sourceWidth,
            int sourceHeight,
            int mainWidth,
            int mainHeight
    ) {
        boolean scissorEnabled = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        if (scissorEnabled) {
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            sharedScissorClipsAvoided++;
        }
        try {
            /*
             * LevelRenderer replacement runs at a point where Mojang may have left
             * render-pass-local scissor state active. glBlitNamedFramebuffer obeys
             * scissor, so leaving that state in place can copy the RT frame into a
             * tiny corner while the rest of the world target stays black.
             */
            GL45C.glBlitNamedFramebuffer(
                    importState.readFramebuffer,
                    drawFramebuffer,
                    0,
                    verticalFlipEnabled() ? sourceHeight : 0,
                    sourceWidth,
                    verticalFlipEnabled() ? 0 : sourceHeight,
                    0,
                    0,
                    mainWidth,
                    mainHeight,
                    GL11C.GL_COLOR_BUFFER_BIT,
                    GL11C.GL_NEAREST
            );
        } finally {
            if (scissorEnabled) {
                GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            }
        }
    }

    private boolean waitForSharedFrameIfNeeded(RtCore.SharedFrameImage sharedImage, int sharedTexture) {
        if (sharedImage.frameStateSequence() < lastSharedWaitedSequence) {
            lastSharedWaitedSequence = -1L;
        }
        if (sharedImage.frameStateSequence() == lastSharedWaitedSequence) {
            sharedSemaphoreWaitSkippedAlreadySatisfied++;
            return true;
        }
        if (sharedImage.syncWin32Handle() == 0L) {
            /*
             * The RT pipeline only exposes latestSharedFrameImage after the Vulkan
             * submission fence has completed. That is a CPU-observed GPU completion
             * point, so a missing external semaphore must not freeze visible
             * presentation into sky-only frames while the per-frame Win32 semaphore
             * path is still being hardened.
             */
            sharedSemaphoreWaitSkippedFenceSatisfied++;
            lastSharedWaitedSequence = sharedImage.frameStateSequence();
            GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);
            return true;
        }
        if (GL.getCapabilities() == null
                || !GL.getCapabilities().GL_EXT_semaphore
                || !GL.getCapabilities().GL_EXT_semaphore_win32) {
            return failSharedSemaphoreWait("requiredOpenGlExternalSemaphoreExtensionsUnavailable", 0);
        }

        int glSemaphore = 0;
        try {
            drainGlErrors();
            glSemaphore = EXTSemaphore.glGenSemaphoresEXT();
            if (glSemaphore == 0) {
                return failSharedSemaphoreWait("glGenSemaphoresEXTReturnedZero", GL11C.glGetError());
            }
            EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(
                    glSemaphore,
                    EXTSemaphoreWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
                    sharedImage.syncWin32Handle()
            );
            int importError = GL11C.glGetError();
            if (importError != GL11C.GL_NO_ERROR) {
                return failSharedSemaphoreWait("glImportSemaphoreWin32HandleEXTFailed", importError);
            }

            EXTSemaphore.glWaitSemaphoreEXT(
                    glSemaphore,
                    new int[0],
                    new int[]{sharedTexture},
                    new int[]{EXTSemaphore.GL_LAYOUT_GENERAL_EXT}
            );
            int waitError = GL11C.glGetError();
            if (waitError != GL11C.GL_NO_ERROR) {
                return failSharedSemaphoreWait("glWaitSemaphoreEXTFailed", waitError);
            }
            sharedSemaphoreWaits++;
            lastSharedWaitedSequence = sharedImage.frameStateSequence();
            return true;
        } finally {
            if (glSemaphore != 0) {
                EXTSemaphore.glDeleteSemaphoresEXT(glSemaphore);
            }
        }
    }

    private SharedImport ensureSharedImport(RtCore.SharedFrameImage sharedImage) {
        if (sharedImport != null && sharedImport.matchesStorage(sharedImage)) {
            sharedImport.markFrameStateSequence(sharedImage.frameStateSequence());
            sharedImportCacheHits++;
            return sharedImport;
        }

        SharedImport cachedImport = null;
        Iterator<SharedImport> iterator = sharedImportCache.iterator();
        while (iterator.hasNext()) {
            SharedImport candidate = iterator.next();
            if (candidate.matchesStorage(sharedImage)) {
                iterator.remove();
                cachedImport = candidate;
                break;
            }
        }
        if (cachedImport != null) {
            sharedImportCache.addFirst(cachedImport);
            cachedImport.markFrameStateSequence(sharedImage.frameStateSequence());
            sharedImport = cachedImport;
            sharedImportCacheHits++;
            return cachedImport;
        }

        sharedImportCacheMisses++;
        int memoryObject = 0;
        int sharedTexture = 0;
        int readFramebuffer = 0;
        try {
            drainGlErrors();
            memoryObject = EXTMemoryObject.glCreateMemoryObjectsEXT();
            if (memoryObject == 0) {
                failShared("glCreateMemoryObjectsEXTReturnedZero", GL11C.glGetError());
                return null;
            }
            EXTMemoryObject.glMemoryObjectParameteriEXT(
                    memoryObject,
                    EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT,
                    sharedImage.dedicatedAllocation() ? GL11C.GL_TRUE : GL11C.GL_FALSE
            );
            EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(
                    memoryObject,
                    sharedImage.allocationSize(),
                    EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
                    sharedImage.win32Handle()
            );
            int importError = GL11C.glGetError();
            if (importError != GL11C.GL_NO_ERROR) {
                failShared("glImportMemoryWin32HandleEXTFailed", importError);
                return null;
            }
            sharedImports++;

            sharedTexture = GL45C.glCreateTextures(GL11C.GL_TEXTURE_2D);
            if (sharedTexture == 0) {
                failShared("glCreateTexturesReturnedZero", GL11C.glGetError());
                return null;
            }
            GL45C.glTextureParameteri(sharedTexture, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL45C.glTextureParameteri(sharedTexture, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            EXTMemoryObject.glTextureStorageMem2DEXT(
                    sharedTexture,
                    1,
                    glInternalFormatForVulkan(sharedImage.vulkanFormat()),
                    sharedImage.width(),
                    sharedImage.height(),
                    memoryObject,
                    0L
            );
            int storageError = GL11C.glGetError();
            if (storageError != GL11C.GL_NO_ERROR) {
                failShared("glTextureStorageMem2DEXTFailed", storageError);
                return null;
            }

            readFramebuffer = GL45C.glCreateFramebuffers();
            GL45C.glNamedFramebufferTexture(readFramebuffer, GL30C.GL_COLOR_ATTACHMENT0, sharedTexture, 0);
            GL45C.glNamedFramebufferReadBuffer(readFramebuffer, GL30C.GL_COLOR_ATTACHMENT0);
            int readStatus = GL45C.glCheckNamedFramebufferStatus(readFramebuffer, GL30C.GL_READ_FRAMEBUFFER);
            if (readStatus != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                failShared("sharedReadFramebufferIncomplete:0x" + Integer.toHexString(readStatus), GL11C.glGetError());
                return null;
            }

            SharedImport imported = new SharedImport(
                    sharedImage.frameStateSequence(),
                    sharedImage.vulkanFormat(),
                    sharedImage.vulkanImage(),
                    sharedImage.vulkanMemory(),
                    sharedImage.width(),
                    sharedImage.height(),
                    glInternalFormatForVulkan(sharedImage.vulkanFormat()),
                    sharedImage.allocationSize(),
                    sharedImage.memoryTypeIndex(),
                    sharedImage.dedicatedAllocation(),
                    memoryObject,
                    sharedTexture,
                    readFramebuffer
            );
            memoryObject = 0;
            sharedTexture = 0;
            readFramebuffer = 0;
            sharedImport = imported;
            sharedImportCache.addFirst(imported);
            evictOldSharedImportsIfNeeded();
            return sharedImport;
        } finally {
            if (readFramebuffer != 0) {
                GL30C.glDeleteFramebuffers(readFramebuffer);
            }
            if (sharedTexture != 0) {
                GL11C.glDeleteTextures(sharedTexture);
            }
            if (memoryObject != 0) {
                EXTMemoryObject.glDeleteMemoryObjectsEXT(memoryObject);
            }
        }
    }

    private boolean failShared(String reason, int glError) {
        sharedFailures++;
        lastSharedFailure = reason + ", glError=0x" + Integer.toHexString(glError);
        return false;
    }

    private boolean failSharedSemaphoreWait(String reason, int glError) {
        sharedSemaphoreWaitFailures++;
        lastSharedSemaphoreWaitFailure = reason + ", glError=0x" + Integer.toHexString(glError);
        return failShared("sharedFrameSemaphoreWaitFailed:" + reason, glError);
    }

    static boolean shouldCheckSharedBlitError(long nextSharedBlit) {
        if (nextSharedBlit <= 0L) {
            throw new IllegalArgumentException("nextSharedBlit must be positive");
        }
        return booleanProperty(SHARED_BLIT_ERROR_CHECKS_ENABLED_PROPERTY, false)
                && (nextSharedBlit <= 4L || nextSharedBlit % 128L == 0L);
    }

    private static int checkedGlTextureName(long handle) {
        if (handle <= 0L || handle > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("OpenGL texture name is outside int range: " + handle);
        }
        return (int) handle;
    }

    private static void drainGlErrors() {
        for (int guard = 0; guard < 16 && GL11C.glGetError() != GL11C.GL_NO_ERROR; guard++) {
            // Drain stale context errors so shared presentation reports only its own calls.
        }
    }

    private static boolean booleanProperty(String property, boolean defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return !"false".equalsIgnoreCase(value.trim());
    }

    private void ensureUploadBuffer(int requiredBytes) {
        if (uploadBuffer != null && uploadBufferBytes >= requiredBytes) {
            return;
        }
        if (uploadBuffer != null) {
            MemoryUtil.memFree(uploadBuffer);
        }
        uploadBuffer = MemoryUtil.memAlloc(requiredBytes);
        uploadBufferBytes = requiredBytes;
    }

    private void destroyRenderThreadResources() {
        closeSharedImport();
        closeSharedDrawTarget();
        cachedMainTargetInterop = null;
        if (presentationTarget != null) {
            presentationTarget.destroyBuffers();
            presentationTarget = null;
            lastUploadedSequence = -1L;
            lastPresentedUploadSequence = -1L;
        }
    }

    private void closeSharedImport() {
        RuntimeException firstFailure = null;
        while (!sharedImportCache.isEmpty()) {
            SharedImport importState = sharedImportCache.removeFirst();
            try {
                importState.close();
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else {
                    firstFailure.addSuppressed(ex);
                }
            }
        }
        sharedImport = null;
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    private void evictOldSharedImportsIfNeeded() {
        while (sharedImportCache.size() > MAX_SHARED_IMPORT_CACHE_ENTRIES) {
            SharedImport evicted = sharedImportCache.removeLast();
            if (evicted == sharedImport) {
                sharedImport = sharedImportCache.peekFirst();
            }
            evicted.close();
            sharedImportCacheEvictions++;
        }
    }

    private void closeSharedDrawTarget() {
        if (sharedDrawTarget != null) {
            sharedDrawTarget.close();
            sharedDrawTarget = null;
        }
    }

    private void recordUploadTelemetry(long elapsedNanos) {
        long millis = elapsedNanos / 1_000_000L;
        lastUploadMillis = millis;
        totalUploadMillis += millis;
        maxUploadMillis = Math.max(maxUploadMillis, millis);
        cpuUploadTiming.record(elapsedNanos);
    }

    private void recordBlitTelemetry(long elapsedNanos) {
        long millis = elapsedNanos / 1_000_000L;
        lastBlitMillis = millis;
        totalBlitMillis += millis;
        maxBlitMillis = Math.max(maxBlitMillis, millis);
        blitTiming.record(elapsedNanos);
    }

    private void recordSharedBlitTelemetry(long elapsedNanos) {
        recordBlitTelemetry(elapsedNanos);
        sharedBlitTiming.record(elapsedNanos);
    }

    private void recordPresentedFrame() {
        long now = System.nanoTime();
        if (firstPresentedNanos == 0L) {
            firstPresentedNanos = now;
        }
        lastPresentedNanos = now;
    }

    private void recordCommittedFrontBuffer() {
        lastSharedLag = "";
    }

    private void recordVisualHoldStaleness(long frameStateSequence, long expectedFrameStateSequence) {
        if (!visualHoldExpired(frameStateSequence, expectedFrameStateSequence)) {
            return;
        }
        visualHeldStaleBlits++;
        lastSharedLag = staleVisualHoldFrameReason(frameStateSequence, expectedFrameStateSequence);
    }

    static boolean visualHoldExpired(long frameStateSequence, long expectedFrameStateSequence) {
        /*
         * A committed front buffer is protected by GPU completion and import
         * ownership, so wall-clock age cannot prove that its scene contents are
         * obsolete. Diagnose staleness from renderer revisions instead: this is
         * deterministic under stalls and keeps the hold policy synchronized with
         * the same bounded sequence fence used for newly acquired shared frames.
         */
        return !sharedFrameFreshEnough(frameStateSequence, expectedFrameStateSequence);
    }

    private long presentationFpsTenths() {
        if (firstPresentedNanos == 0L || lastPresentedNanos <= firstPresentedNanos || blits <= 1L) {
            return 0L;
        }
        long elapsedNanos = lastPresentedNanos - firstPresentedNanos;
        return ((blits - 1L) * 10_000_000_000L) / elapsedNanos;
    }

    private static long averageMillis(long totalMillis, long count) {
        return count <= 0L ? 0L : totalMillis / count;
    }

    private static long nanosToMicros(long nanos) {
        if (nanos <= 0L) {
            return 0L;
        }
        return Math.max(1L, (nanos + 999L) / 1_000L);
    }

    public record PresentationSummary(
            boolean enabled,
            boolean verticalFlip,
            long calls,
            long uploads,
            long blits,
            boolean gpuSharedEnabled,
            long sharedAttempts,
            long sharedImports,
            long sharedImportCacheHits,
            long sharedImportCacheMisses,
            long sharedImportCacheEvictions,
            int sharedImportCacheSize,
            long sharedBlits,
            long sameDeviceVulkanCopies,
            long sharedCachedBlits,
            long heldBlits,
            long visualHeldBlits,
            long visualHeldStaleBlits,
            long sharedSemaphoreWaits,
            long sharedSemaphoreWaitSkippedAlreadySatisfied,
            long sharedSemaphoreWaitSkippedFenceSatisfied,
            long sharedSemaphoreWaitFailures,
            long sharedScissorClipsAvoided,
            long lastSharedWaitedSequence,
            long sharedSkippedDisabled,
            long sharedSkippedUnavailable,
            long sharedFailures,
            long sharedLaggedFramesPresented,
            long sharedRejectedStaleFrames,
            long sharedRejectedMissingSemaphores,
            long lastSharedSequence,
            long lastExpectedFrameStateSequence,
            int lastSharedSourceWidth,
            int lastSharedSourceHeight,
            int lastSharedTargetWidth,
            int lastSharedTargetHeight,
            long skippedDisabled,
            long skippedWrongThread,
            long skippedMissingTarget,
            long skippedMissingSnapshot,
            long skippedStaleSnapshot,
            long failures,
            long lastUploadedSequence,
            int targetWidth,
            int targetHeight,
            int uploadBufferBytes,
            long lastUploadMillis,
            long maxUploadMillis,
            long averageUploadMillis,
            long lastBlitMillis,
            long maxBlitMillis,
            long averageBlitMillis,
            String fps,
            String visualFps200ms,
            String visualFps1s,
            String visualLow250msFps,
            long visualCurrentStallMillis,
            long visualMaxStallMillis,
            long wsiQueuedVisualSequences,
            long wsiConfirmedVisualSequences,
            long uniqueVisualPresentations,
            long ignoredNonProgressPresentations,
            long lastUniqueVisualSequence,
            String lastFailure,
            String lastSharedFailure,
            String lastSharedLag,
            String lastSharedSemaphoreWaitFailure,
            TimingSnapshot presentTiming,
            TimingSnapshot cpuUploadTiming,
            TimingSnapshot blitTiming,
            TimingSnapshot sharedTotalTiming,
            TimingSnapshot sharedExportTiming,
            TimingSnapshot sharedImportTiming,
            TimingSnapshot sharedDrawTargetTiming,
            TimingSnapshot sharedSemaphoreWaitTiming,
            TimingSnapshot sharedBlitTiming
    ) {
        public PresentationSummary {
            lastFailure = lastFailure == null ? "" : lastFailure;
            visualFps200ms = Objects.requireNonNull(visualFps200ms, "visualFps200ms");
            visualFps1s = Objects.requireNonNull(visualFps1s, "visualFps1s");
            visualLow250msFps = Objects.requireNonNull(visualLow250msFps, "visualLow250msFps");
            if (visualCurrentStallMillis < 0L || visualMaxStallMillis < 0L
                    || wsiQueuedVisualSequences < 0L || wsiConfirmedVisualSequences < 0L
                    || uniqueVisualPresentations < 0L || ignoredNonProgressPresentations < 0L
                    || lastUniqueVisualSequence < -1L) {
                throw new IllegalArgumentException("visual presentation summary values must not be negative");
            }
            lastSharedFailure = lastSharedFailure == null ? "" : lastSharedFailure;
            lastSharedLag = lastSharedLag == null ? "" : lastSharedLag;
            lastSharedSemaphoreWaitFailure =
                    lastSharedSemaphoreWaitFailure == null ? "" : lastSharedSemaphoreWaitFailure;
            presentTiming = Objects.requireNonNull(presentTiming, "presentTiming");
            cpuUploadTiming = Objects.requireNonNull(cpuUploadTiming, "cpuUploadTiming");
            blitTiming = Objects.requireNonNull(blitTiming, "blitTiming");
            sharedTotalTiming = Objects.requireNonNull(sharedTotalTiming, "sharedTotalTiming");
            sharedExportTiming = Objects.requireNonNull(sharedExportTiming, "sharedExportTiming");
            sharedImportTiming = Objects.requireNonNull(sharedImportTiming, "sharedImportTiming");
            sharedDrawTargetTiming = Objects.requireNonNull(sharedDrawTargetTiming, "sharedDrawTargetTiming");
            sharedSemaphoreWaitTiming = Objects.requireNonNull(sharedSemaphoreWaitTiming, "sharedSemaphoreWaitTiming");
            sharedBlitTiming = Objects.requireNonNull(sharedBlitTiming, "sharedBlitTiming");
        }

        public boolean hasPresentedFrame() {
            return (uploads > 0L || sharedBlits > 0L)
                    && blits > 0L
                    && (lastUploadedSequence >= 0L || lastSharedSequence >= 0L);
        }

        public String asLogFragment() {
            return "rtPresentation{enabled=" + enabled
                    + ", verticalFlip=" + verticalFlip
                    + ", calls=" + calls
                    + ", uploads=" + uploads
                    + ", blits=" + blits
                    + ", gpuSharedEnabled=" + gpuSharedEnabled
                    + ", sharedAttempts=" + sharedAttempts
                    + ", sharedImports=" + sharedImports
                    + ", sharedImportCacheHits=" + sharedImportCacheHits
                    + ", sharedImportCacheMisses=" + sharedImportCacheMisses
                    + ", sharedImportCacheEvictions=" + sharedImportCacheEvictions
                    + ", sharedImportCacheSize=" + sharedImportCacheSize
                    + ", sharedBlits=" + sharedBlits
                    + ", sameDeviceVulkanCopies=" + sameDeviceVulkanCopies
                    + ", sharedCachedBlits=" + sharedCachedBlits
                    + ", heldBlits=" + heldBlits
                    + ", visualHeldBlits=" + visualHeldBlits
                    + ", visualHeldStaleBlits=" + visualHeldStaleBlits
                    + ", sharedSemaphoreWaits=" + sharedSemaphoreWaits
                    + ", sharedSemaphoreWaitSkippedAlreadySatisfied=" + sharedSemaphoreWaitSkippedAlreadySatisfied
                    + ", sharedSemaphoreWaitSkippedFenceSatisfied=" + sharedSemaphoreWaitSkippedFenceSatisfied
                    + ", sharedSemaphoreWaitFailures=" + sharedSemaphoreWaitFailures
                    + ", sharedScissorClipsAvoided=" + sharedScissorClipsAvoided
                    + ", lastSharedWaitedSequence=" + lastSharedWaitedSequence
                    + ", sharedSkippedDisabled=" + sharedSkippedDisabled
                    + ", sharedSkippedUnavailable=" + sharedSkippedUnavailable
                    + ", sharedFailures=" + sharedFailures
                    + ", sharedLaggedFramesPresented=" + sharedLaggedFramesPresented
                    + ", sharedRejectedStaleFrames=" + sharedRejectedStaleFrames
                    + ", sharedRejectedMissingSemaphores=" + sharedRejectedMissingSemaphores
                    + ", lastSharedSequence=" + lastSharedSequence
                    + ", lastExpectedFrameStateSequence=" + lastExpectedFrameStateSequence
                    + ", lastSharedSource=" + lastSharedSourceWidth + "x" + lastSharedSourceHeight
                    + ", lastSharedTarget=" + lastSharedTargetWidth + "x" + lastSharedTargetHeight
                    + ", skippedDisabled=" + skippedDisabled
                    + ", skippedWrongThread=" + skippedWrongThread
                    + ", skippedMissingTarget=" + skippedMissingTarget
                    + ", skippedMissingSnapshot=" + skippedMissingSnapshot
                    + ", skippedStaleSnapshot=" + skippedStaleSnapshot
                    + ", failures=" + failures
                    + ", lastUploadedSequence=" + lastUploadedSequence
                    + ", target=" + targetWidth + "x" + targetHeight
                    + ", uploadBufferBytes=" + uploadBufferBytes
                    + ", fps=" + fps
                    + ", wsiConfirmedFps200ms=" + visualFps200ms
                    + ", wsiConfirmedFps1s=" + visualFps1s
                    + ", wsiConfirmedLow250msFps=" + visualLow250msFps
                    + ", wsiConfirmedCurrentStallMillis=" + visualCurrentStallMillis
                    + ", wsiConfirmedMaxStallMillis=" + visualMaxStallMillis
                    + ", wsiQueuedVisualSequences=" + wsiQueuedVisualSequences
                    + ", wsiConfirmedVisualSequences=" + wsiConfirmedVisualSequences
                    + ", uniqueWsiConfirmedPresentations=" + uniqueVisualPresentations
                    + ", ignoredNonProgressWsiConfirmations=" + ignoredNonProgressPresentations
                    + ", lastUniqueWsiConfirmedSequence=" + lastUniqueVisualSequence
                    + ", lastUploadMillis=" + lastUploadMillis
                    + ", maxUploadMillis=" + maxUploadMillis
                    + ", avgUploadMillis=" + averageUploadMillis
                    + ", lastBlitMillis=" + lastBlitMillis
                    + ", maxBlitMillis=" + maxBlitMillis
                    + ", avgBlitMillis=" + averageBlitMillis
                    + ", timing=" + timingLogFragment()
                    + (lastFailure.isBlank() ? "" : ", lastFailure=" + lastFailure)
                    + (lastSharedFailure.isBlank() ? "" : ", lastSharedFailure=" + lastSharedFailure)
                    + (lastSharedLag.isBlank() ? "" : ", lastSharedLag=" + lastSharedLag)
                    + (lastSharedSemaphoreWaitFailure.isBlank()
                    ? ""
                    : ", lastSharedSemaphoreWaitFailure=" + lastSharedSemaphoreWaitFailure)
                    + "}";
        }

        public String timingLogFragment() {
            return "timing{"
                    + presentTiming.asLogFragment()
                    + ", " + cpuUploadTiming.asLogFragment()
                    + ", " + blitTiming.asLogFragment()
                    + ", " + sharedTotalTiming.asLogFragment()
                    + ", " + sharedExportTiming.asLogFragment()
                    + ", " + sharedImportTiming.asLogFragment()
                    + ", " + sharedDrawTargetTiming.asLogFragment()
                    + ", " + sharedSemaphoreWaitTiming.asLogFragment()
                    + ", " + sharedBlitTiming.asLogFragment()
                    + "}";
        }

        public String timingOverlayFragment() {
            return "present " + presentTiming.lastMicros() + " us"
                    + " | shared " + sharedTotalTiming.lastMicros() + " us"
                    + " | exp " + sharedExportTiming.lastMicros() + " us"
                    + " | wait " + sharedSemaphoreWaitTiming.lastMicros() + " us"
                    + " | blit " + sharedBlitTiming.lastMicros() + " us";
        }

        /** Compact timing/state form used by the cross-layer takeover trace. */
        public String takeoverTimingFragment() {
            return "presentation{blits=" + blits
                    + ", sharedBlits=" + sharedBlits
                    + ", held=" + heldBlits
                    + ", failures=" + failures
                    + ", presentUs=" + presentTiming.lastMicros()
                    + ", sharedUs=" + sharedTotalTiming.lastMicros()
                    + ", importUs=" + sharedImportTiming.lastMicros()
                    + ", waitUs=" + sharedSemaphoreWaitTiming.lastMicros()
                    + ", blitUs=" + sharedBlitTiming.lastMicros()
                    + "}";
        }

        public String extentOverlayFragment() {
            if (lastSharedSourceWidth > 0 && lastSharedSourceHeight > 0) {
                return "src " + lastSharedSourceWidth + "x" + lastSharedSourceHeight
                        + " -> " + lastSharedTargetWidth + "x" + lastSharedTargetHeight;
            }
            if (targetWidth > 0 && targetHeight > 0) {
                return "cpu " + targetWidth + "x" + targetHeight;
            }
            return "src none";
        }
    }

    public record TimingSnapshot(
            String name,
            long samples,
            long lastMicros,
            long maxMicros,
            long averageMicros
    ) {
        public TimingSnapshot {
            name = Objects.requireNonNull(name, "name");
            if (samples < 0L || lastMicros < 0L || maxMicros < 0L || averageMicros < 0L) {
                throw new IllegalArgumentException("timing values must not be negative");
            }
        }

        public String asLogFragment() {
            return name
                    + "{samples=" + samples
                    + ", lastMicros=" + lastMicros
                    + ", maxMicros=" + maxMicros
                    + ", avgMicros=" + averageMicros
                    + "}";
        }
    }

    private static final class StageTiming {
        private final String name;
        private long samples;
        private long lastMicros;
        private long maxMicros;
        private long totalMicros;

        private StageTiming(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        private void record(long elapsedNanos) {
            long micros = nanosToMicros(elapsedNanos);
            samples++;
            lastMicros = micros;
            maxMicros = Math.max(maxMicros, micros);
            totalMicros += micros;
        }

        private TimingSnapshot snapshot() {
            return new TimingSnapshot(
                    name,
                    samples,
                    lastMicros,
                    maxMicros,
                    samples == 0L ? 0L : totalMicros / samples
            );
        }
    }

    static String fpsString(long tenths) {
        return (tenths / 10L) + "." + Math.abs(tenths % 10L);
    }

    static boolean cachedSharedBlitAvailable(
            long latestSharedSequence,
            long lastPresentedSharedSequence,
            boolean hasCachedSharedImport
    ) {
        return cachedSharedBlitAvailable(latestSharedSequence, lastPresentedSharedSequence, hasCachedSharedImport, -1L);
    }

    static boolean cachedSharedBlitAvailable(
            long latestSharedSequence,
            long lastPresentedSharedSequence,
            boolean hasCachedSharedImport,
            long expectedFrameStateSequence
    ) {
        return hasCachedSharedImport
                && latestSharedSequence >= 0L
                && latestSharedSequence == lastPresentedSharedSequence
                && sharedFramePresentable(latestSharedSequence, expectedFrameStateSequence);
    }

    static boolean heldSharedBlitAvailable(
            long lastPresentedSharedSequence,
            boolean hasCachedSharedImport,
            long importedFrameStateSequence
    ) {
        return heldSharedBlitAvailable(
                lastPresentedSharedSequence,
                hasCachedSharedImport,
                importedFrameStateSequence,
                -1L
        );
    }

    static boolean heldSharedBlitAvailable(
            long lastPresentedSharedSequence,
            boolean hasCachedSharedImport,
            long importedFrameStateSequence,
            long expectedFrameStateSequence
    ) {
        return hasCachedSharedImport
                && lastPresentedSharedSequence >= 0L
                && importedFrameStateSequence == lastPresentedSharedSequence
                && sharedFramePresentable(lastPresentedSharedSequence, expectedFrameStateSequence);
    }

    static boolean heldCpuReadbackBlitAvailable(
            long lastUploadedSequence,
            boolean hasPresentationTarget,
            long expectedFrameStateSequence
    ) {
        return hasPresentationTarget
                && lastUploadedSequence >= 0L
                && sharedFramePresentable(lastUploadedSequence, expectedFrameStateSequence);
    }

    static boolean visualHeldSharedBlitAvailable(
            long lastPresentedSharedSequence,
            boolean hasCachedSharedImport,
            long importedFrameStateSequence,
            long expectedFrameStateSequence
    ) {
        return hasCachedSharedImport
                && reusableVisualHoldFrame(lastPresentedSharedSequence, expectedFrameStateSequence)
                && importedFrameStateSequence == lastPresentedSharedSequence;
    }

    static boolean visualHeldCpuReadbackBlitAvailable(
            long lastPresentedUploadSequence,
            boolean hasPresentationTarget,
            long expectedFrameStateSequence
    ) {
        return hasPresentationTarget
                && reusableVisualHoldFrame(lastPresentedUploadSequence, expectedFrameStateSequence);
    }

    static boolean cpuReadbackSnapshotPresentable(long snapshotFrameStateSequence, long expectedFrameStateSequence) {
        return sharedFramePresentable(snapshotFrameStateSequence, expectedFrameStateSequence);
    }

    static boolean reusableVisualHoldFrame(long frameStateSequence, long expectedFrameStateSequence) {
        /*
         * This is front-buffer ownership, not a fresh-frame claim. Once the RT
         * path has successfully taken over the main world target, transient
         * GPUScene/TLAS/material misses must not leak as a blue fail-closed
         * clear. A stale visual hold is still diagnosed through
         * visualHeldStaleBlits and fails the sustained smoke gate; the runtime
         * policy here is only to keep the last committed RT image visible
         * instead of flashing an invalid standby color.
         */
        return frameStateSequence >= 0L
                && (expectedFrameStateSequence < 0L || frameStateSequence <= expectedFrameStateSequence);
    }

    public static boolean sharedFrameFreshEnough(long sharedFrameSequence, long expectedFrameStateSequence) {
        if (sharedFrameSequence < 0L) {
            return false;
        }
        if (expectedFrameStateSequence < 0L) {
            return true;
        }
        if (sharedFrameSequence > expectedFrameStateSequence) {
            return false;
        }
        return expectedFrameStateSequence - sharedFrameSequence <= MAX_SHARED_FRAME_SEQUENCE_LAG;
    }

    static boolean sharedFramePresentable(long sharedFrameSequence, long expectedFrameStateSequence) {
        /*
         * A completed GPU image is a front buffer, not a promise that RT dispatch
         * has exactly matched Minecraft's CPU frame counter. UE/RDG-style present
         * ownership can keep the last completed output visible briefly while the
         * next frame is still rendering, but Minecraft gameplay cannot tolerate
         * an unbounded old world image after chunk, light, or block mutations.
         * Keep this synchronized with smoke freshness so logs, tests, and the
         * render-thread path share one fail-closed freshness contract.
         */
        return sharedFrameFreshEnough(sharedFrameSequence, expectedFrameStateSequence);
    }

    static boolean sharedFramePresentable(
            long sharedFrameSequence,
            long expectedFrameStateSequence,
        boolean foregroundEpochCompatible
    ) {
        if (foregroundEpochCompatible) {
            return sharedFrameSequence >= 0L
                    && (expectedFrameStateSequence < 0L || sharedFrameSequence <= expectedFrameStateSequence);
        }
        return sharedFramePresentable(sharedFrameSequence, expectedFrameStateSequence);
    }

    static String staleSharedFrameReason(long sharedFrameSequence, long expectedFrameStateSequence) {
        return "staleSharedFrame:sharedSeq=" + sharedFrameSequence
                + ", expectedSeq=" + expectedFrameStateSequence
                + ", maxLag=" + MAX_SHARED_FRAME_SEQUENCE_LAG;
    }

    static String staleVisualHoldFrameReason(long frameStateSequence, long expectedFrameStateSequence) {
        return "staleVisualHoldFrame:frameSeq=" + frameStateSequence
                + ", expectedSeq=" + expectedFrameStateSequence
                + ", maxLag=" + MAX_SHARED_FRAME_SEQUENCE_LAG;
    }

    static String nonPresentableSharedFrameReason(long sharedFrameSequence, long expectedFrameStateSequence) {
        return "nonPresentableSharedFrame:sharedSeq=" + sharedFrameSequence
                + ", expectedSeq=" + expectedFrameStateSequence;
    }

    static boolean sameSharedImportStorage(RtCore.SharedFrameImage left, RtCore.SharedFrameImage right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        return left.vulkanImage() == right.vulkanImage()
                && left.vulkanMemory() == right.vulkanMemory()
                && left.width() == right.width()
                && left.height() == right.height()
                && left.vulkanFormat() == right.vulkanFormat()
                && glInternalFormatForVulkan(left.vulkanFormat())
                == glInternalFormatForVulkan(right.vulkanFormat())
                && left.allocationSize() == right.allocationSize()
                && left.memoryTypeIndex() == right.memoryTypeIndex()
                && left.dedicatedAllocation() == right.dedicatedAllocation();
    }

    private void recordSharedLagIfNeeded(long sharedFrameSequence, long expectedFrameStateSequence) {
        if (sharedFrameFreshEnough(sharedFrameSequence, expectedFrameStateSequence)) {
            return;
        }
        sharedLaggedFramesPresented++;
        lastSharedLag = staleSharedFrameReason(sharedFrameSequence, expectedFrameStateSequence);
    }

    private static int glInternalFormatForVulkan(int vulkanFormat) {
        if (vulkanFormat == VK10.VK_FORMAT_R8G8B8A8_UNORM) {
            return GL11C.GL_RGBA8;
        }
        throw new IllegalArgumentException("unsupported Vulkan presentation format: " + vulkanFormat);
    }

    private enum CachedSharedPresentationMode {
        FRESH_CURRENT,
        HELD_FRESH,
        HELD_VISUAL_ONLY
    }

    private record MainTargetInterop(
            RenderTarget renderTarget,
            GpuTexture colorTexture,
            GpuTextureView colorTextureView,
            int width,
            int height,
            boolean openGlExternalMemoryCandidate,
            long colorTextureHandle
    ) {
        private boolean matches(
                RenderTarget currentRenderTarget,
                GpuTexture currentColorTexture,
                GpuTextureView currentColorTextureView,
                int currentWidth,
                int currentHeight
        ) {
            return renderTarget == currentRenderTarget
                    && colorTexture == currentColorTexture
                    && colorTextureView == currentColorTextureView
                    && width == currentWidth
                    && height == currentHeight;
        }
    }

    private record SharedDrawTarget(
            int colorTexture,
            int width,
            int height,
            int framebuffer
    ) implements AutoCloseable {
        private boolean matches(int currentColorTexture, int currentWidth, int currentHeight) {
            return colorTexture == currentColorTexture
                    && width == currentWidth
                    && height == currentHeight;
        }

        @Override
        public void close() {
            GL30C.glDeleteFramebuffers(framebuffer);
        }
    }

    private static final class SharedImport implements AutoCloseable {
        private long frameStateSequence;
        private final int vulkanFormat;
        private final long vulkanImage;
        private final long vulkanMemory;
        private final int width;
        private final int height;
        private final int glInternalFormat;
        private final long allocationSize;
        private final int memoryTypeIndex;
        private final boolean dedicatedAllocation;
        private final int memoryObject;
        private final int texture;
        private final int readFramebuffer;

        private SharedImport(
                long frameStateSequence,
                int vulkanFormat,
                long vulkanImage,
                long vulkanMemory,
                int width,
                int height,
                int glInternalFormat,
                long allocationSize,
                int memoryTypeIndex,
                boolean dedicatedAllocation,
                int memoryObject,
                int texture,
                int readFramebuffer
        ) {
            markFrameStateSequence(frameStateSequence);
            this.vulkanFormat = vulkanFormat;
            this.vulkanImage = vulkanImage;
            this.vulkanMemory = vulkanMemory;
            this.width = width;
            this.height = height;
            this.glInternalFormat = glInternalFormat;
            this.allocationSize = allocationSize;
            this.memoryTypeIndex = memoryTypeIndex;
            this.dedicatedAllocation = dedicatedAllocation;
            this.memoryObject = memoryObject;
            this.texture = texture;
            this.readFramebuffer = readFramebuffer;
        }

        private boolean matchesStorage(RtCore.SharedFrameImage image) {
            return vulkanImage == image.vulkanImage()
                    && vulkanMemory == image.vulkanMemory()
                    && width == image.width()
                    && height == image.height()
                    && vulkanFormat == image.vulkanFormat()
                    && glInternalFormat == glInternalFormatForVulkan(image.vulkanFormat())
                    && allocationSize == image.allocationSize()
                    && memoryTypeIndex == image.memoryTypeIndex()
                    && dedicatedAllocation == image.dedicatedAllocation();
        }

        private void markFrameStateSequence(long sequence) {
            if (sequence < 0L) {
                throw new IllegalArgumentException("frameStateSequence must not be negative");
            }
            frameStateSequence = sequence;
        }

        private long frameStateSequence() {
            return frameStateSequence;
        }

        @Override
        public void close() {
            GL30C.glDeleteFramebuffers(readFramebuffer);
            GL11C.glDeleteTextures(texture);
            EXTMemoryObject.glDeleteMemoryObjectsEXT(memoryObject);
        }
    }
}
