package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingSnapshot;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Records the one-way handoff from Minecraft terrain loading to a presentable RT front.
 *
 * <p>The timestamps use one process-local monotonic origin so smoke can prove that RT
 * finished before vanilla removes its loading screen. This is deliberately telemetry,
 * not a synchronization primitive: Minecraft remains the owner of its loading UI.</p>
 */
public final class RtTakeoverTelemetry {
    private static final long UNSET = -1L;
    private static final int STABLE_ACTIVE_FRAME_SAMPLES = 8;

    private final EnumSet<Stage> observedStages = EnumSet.noneOf(Stage.class);
    private long lastForegroundFingerprint = Long.MIN_VALUE;
    private boolean loadingObserved;
    private long dispatchesBeforeWorld;
    private long loadingHiddenMillis = UNSET;
    private long rtTraceMillis = UNSET;
    private long firstCompleteRtFrameMillis = UNSET;
    private long firstPresentMillis = UNSET;
    private long rtActiveMillis = UNSET;
    private long stableLowFpsSampleMillis = UNSET;
    private double stableLowFps = Double.NaN;
    private int activeFrameSamples;
    private double minimumActiveFrameFps = Double.POSITIVE_INFINITY;
    /*
     * RT ACTIVE is set while the current Minecraft renderFrame is being presented.
     * The interval reported at the next renderFrame start therefore straddles the
     * handoff and can still contain loading/bootstrap work. Arm on that boundary,
     * then sample only intervals whose start and end both occurred after ACTIVE.
     */
    private boolean stableActiveIntervalSamplingArmed;
    private int discardedActiveBoundaryIntervals;
    private final List<ActiveFrameSample> stableActiveFrameSamples = new ArrayList<>(STABLE_ACTIVE_FRAME_SAMPLES);

    public synchronized void beginWorld(long dispatchesBeforeWorld) {
        if (dispatchesBeforeWorld < 0L) {
            throw new IllegalArgumentException("dispatchesBeforeWorld must not be negative");
        }
        this.dispatchesBeforeWorld = dispatchesBeforeWorld;
        RtTakeoverTimeline.resetEdges();
        loadingObserved = false;
        loadingHiddenMillis = UNSET;
        rtTraceMillis = UNSET;
        firstCompleteRtFrameMillis = UNSET;
        firstPresentMillis = UNSET;
        rtActiveMillis = UNSET;
        stableLowFpsSampleMillis = UNSET;
        stableLowFps = Double.NaN;
        activeFrameSamples = 0;
        minimumActiveFrameFps = Double.POSITIVE_INFINITY;
        stableActiveIntervalSamplingArmed = false;
        discardedActiveBoundaryIntervals = 0;
        stableActiveFrameSamples.clear();
        observedStages.clear();
        lastForegroundFingerprint = Long.MIN_VALUE;
    }

    public synchronized void observeStage(Stage stage, String details) {
        if (!observedStages.add(stage)) {
            return;
        }
        logStage(stage, details);
    }

    public synchronized void observeForegroundEpoch(long viewRevision, Iterable<top.ceroxe.mcvulkanrt.renderer.scene.SectionKey> keys) {
        long fingerprint = 0L;
        int sections = 0;
        for (top.ceroxe.mcvulkanrt.renderer.scene.SectionKey key : keys) {
            long value = Integer.toUnsignedLong(key.x()) * 0x9E3779B185EBCA87L;
            value ^= Integer.toUnsignedLong(key.y()) * 0xC2B2AE3D27D4EB4FL;
            value ^= Integer.toUnsignedLong(key.z()) * 0x165667B19E3779F9L;
            value ^= value >>> 30;
            value *= 0xBF58476D1CE4E5B9L;
            value ^= value >>> 27;
            value *= 0x94D049BB133111EBL;
            fingerprint ^= value ^ value >>> 31;
            sections++;
        }
        if (fingerprint == lastForegroundFingerprint) {
            return;
        }
        lastForegroundFingerprint = fingerprint;
        logStage(Stage.FOREGROUND_EPOCH, "viewRevision=" + viewRevision
                + ", sections=" + sections
                + ", fingerprint=0x" + Long.toUnsignedString(fingerprint, 16));
    }

    public synchronized void observeLoadingScreen(boolean loadingScreenActive) {
        if (loadingScreenActive) {
            loadingObserved = true;
        }
    }

    synchronized void observeLoadingHidden() {
        observeLoadingHidden(() -> "details=unavailable");
    }

    /**
     * Captures one immutable ownership snapshot at the vanilla loading-close
     * edge.  The supplier is deliberately lazy because this method remains on
     * Minecraft's render path after the edge has already been observed.
     */
    public synchronized void observeLoadingHidden(Supplier<String> details) {
        Objects.requireNonNull(details, "details");
        if (loadingHiddenMillis == UNSET) {
            loadingObserved = true;
            loadingHiddenMillis = elapsedMillis();
            logTransition("loadingHidden", details.get());
            log();
        }
    }

    public synchronized void observeTrace(long frameDispatches) {
        if (frameDispatches < 0L) {
            throw new IllegalArgumentException("frameDispatches must not be negative");
        }
        if (frameDispatches > dispatchesBeforeWorld && rtTraceMillis == UNSET) {
            rtTraceMillis = elapsedMillis();
            log();
        }
    }

    public synchronized void observeCompleteRtFrame() {
        if (firstCompleteRtFrameMillis == UNSET) {
            firstCompleteRtFrameMillis = elapsedMillis();
            log();
        }
    }

    public synchronized void observePresentedAndActive() {
        observePresentedAndActive(() -> "details=unavailable");
    }

    /**
     * Emits the exact renderer-owned admission state only on the first
     * accepted RT presentation.  This makes an early ACTIVE transition
     * diagnosable without adding string work to later presentation frames.
     */
    public synchronized void observePresentedAndActive(Supplier<String> details) {
        Objects.requireNonNull(details, "details");
        long now = elapsedMillis();
        boolean stateChanged = false;
        if (firstPresentMillis == UNSET) {
            firstPresentMillis = now;
            stateChanged = true;
        }
        if (rtActiveMillis == UNSET) {
            rtActiveMillis = now;
            stableActiveIntervalSamplingArmed = false;
            logTransition("rtActive", details.get());
            stateChanged = true;
        }
        if (stateChanged) {
            log();
        }
    }

    /**
     * Captures a small post-takeover window instead of using the process-wide
     * FPS minimum, which includes menu and loading frames unrelated to RT.
     */
    public synchronized void observeStableActiveFrame(
            double currentFps,
            long currentFrameMillis,
            MinecraftRenderFrameTiming.FrameSummary minecraftFrame,
            RtTakeoverBridgeTelemetry.Snapshot bridgeFrame,
            FrameEndTimingSnapshot rendererFrame,
            RtCore.NativeFrameTiming nativeFrame,
            RtCore.DynamicGenerationState dynamicGenerationState,
            RtCore.RuntimeActivity runtimeActivity,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            RtPresentationBridge.PresentationSummary presentation
    ) {
        if (rtActiveMillis == UNSET || stableLowFpsSampleMillis != UNSET
                || !Double.isFinite(currentFps) || currentFps <= 0.0D || currentFrameMillis <= 0L) {
            return;
        }
        if (!stableActiveIntervalSamplingArmed) {
            stableActiveIntervalSamplingArmed = true;
            discardedActiveBoundaryIntervals++;
            return;
        }
        if (!correlatedFrameTelemetryAvailable(minecraftFrame, bridgeFrame)) {
            return;
        }
        activeFrameSamples++;
        minimumActiveFrameFps = Math.min(minimumActiveFrameFps, currentFps);
        stableActiveFrameSamples.add(new ActiveFrameSample(currentFps, currentFrameMillis));
        logFrameTrace(
                currentFps,
                currentFrameMillis,
                minecraftFrame,
                bridgeFrame,
                rendererFrame,
                nativeFrame,
                dynamicGenerationState,
                runtimeActivity,
                sceneReadiness,
                rendererBacklog,
                presentation
        );
        if (activeFrameSamples >= STABLE_ACTIVE_FRAME_SAMPLES) {
            stableLowFpsSampleMillis = elapsedMillis();
            stableLowFps = minimumActiveFrameFps;
            log();
        }
    }

    /* Keeps the state-machine self-test independent from renderer construction. */
    public synchronized void observeStableActiveFrame(double currentFps, long currentFrameMillis) {
        observeStableActiveFrame(
                currentFps,
                currentFrameMillis,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    public static boolean correlatedFrameTelemetryAvailable(
            MinecraftRenderFrameTiming.FrameSummary minecraftFrame,
            RtTakeoverBridgeTelemetry.Snapshot bridgeFrame
    ) {
        if (minecraftFrame == null && bridgeFrame == null) {
            return true;
        }
        return minecraftFrame != null
                && bridgeFrame != null
                && minecraftFrame.frameSequence() > 0L
                && minecraftFrame.frameSequence() == bridgeFrame.frameSequence();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                loadingHiddenMillis,
                rtTraceMillis,
                firstPresentMillis,
                firstCompleteRtFrameMillis,
                rtActiveMillis,
                stableLowFpsSampleMillis,
                stableLowFps,
                activeFrameSamples,
                discardedActiveBoundaryIntervals,
                List.copyOf(stableActiveFrameSamples)
        );
    }

    private long elapsedMillis() {
        return RtTakeoverTimeline.elapsedMillis();
    }

    private void log() {
        MCVulkanRT.LOGGER.info("rt takeover telemetry: {}", snapshot().asLogFragment());
    }

    private void logStage(Stage stage, String details) {
        MCVulkanRT.LOGGER.info(
                "rt takeover stage: T={}ms, stage={}, {}",
                elapsedMillis(),
                stage.logName,
                details == null || details.isBlank() ? "details=none" : details
        );
    }

    private void logTransition(String transition, String details) {
        MCVulkanRT.LOGGER.info(
                "rt takeover admission: T={}ms, transition={}, {}",
                elapsedMillis(),
                transition,
                details == null || details.isBlank() ? "details=none" : details
        );
    }

    public enum Stage {
        FIRST_FRAME_STATE("firstFrameState"),
        FIRST_TERRAIN_PREPARE("firstTerrainPrepare"),
        FIRST_CPU_MESH_UPDATE("firstCpuMeshUpdate"),
        FIRST_NATIVE_ACCEPT("firstNativeAccept"),
        FOREGROUND_EPOCH("foregroundEpoch");

        private final String logName;

        Stage(String logName) {
            this.logName = logName;
        }
    }

    private void logFrameTrace(
            double currentFps,
            long currentFrameMillis,
            MinecraftRenderFrameTiming.FrameSummary minecraftFrame,
            RtTakeoverBridgeTelemetry.Snapshot bridgeFrame,
            FrameEndTimingSnapshot rendererFrame,
            RtCore.NativeFrameTiming nativeFrame,
            RtCore.DynamicGenerationState dynamicGenerationState,
            RtCore.RuntimeActivity runtimeActivity,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            RtPresentationBridge.PresentationSummary presentation
    ) {
        if (minecraftFrame == null || bridgeFrame == null || rendererFrame == null || nativeFrame == null
                || dynamicGenerationState == null
                || runtimeActivity == null || sceneReadiness == null || rendererBacklog == null || presentation == null) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt takeover frame trace: T={}ms, activeSample={}, fps={}, intervalMs={}, {}, {}, {}, {}, {}, {}, {}, {}, {}",
                elapsedMillis(),
                activeFrameSamples,
                String.format(Locale.ROOT, "%.1f", currentFps),
                currentFrameMillis,
                minecraftFrameFragment(minecraftFrame),
                bridgeFrame.asLogFragment(),
                rendererFrameFragment(rendererFrame),
                nativeFrame.asLogFragment(),
                runtimeActivity.asLogFragment(),
                dynamicGenerationState.asLogFragment(),
                sceneReadiness.asLogFragment(),
                rendererBacklog.asLogFragment(),
                presentation.takeoverTimingFragment()
        );
    }

    private static String minecraftFrameFragment(MinecraftRenderFrameTiming.FrameSummary frame) {
        if (frame == null || !frame.valid()) {
            return "mc{valid=false}";
        }
        return "mc{seq=" + frame.frameSequence()
                + ", totalUs=" + frame.totalMicros()
                + ", extractUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.GAME_EXTRACT) / 1_000L
                + ", renderUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.GAME_RENDER) / 1_000L
                + ", presentUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.SURFACE_PRESENT) / 1_000L
                + ", limiterUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.FRAME_LIMITER) / 1_000L
                + ", flushUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH) / 1_000L
                + ", rtCoreUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE) / 1_000L
                + ", smokeUs=" + frame.stageNanos(MinecraftRenderFrameTiming.Stage.FRAME_END_SMOKE) / 1_000L
                + "}";
    }

    private static String rendererFrameFragment(FrameEndTimingSnapshot frame) {
        if (frame == null) {
            return "renderer{valid=false}";
        }
        return "renderer{totalUs=" + frame.total().lastMicros()
                + ", drainUs=" + frame.drain().lastMicros()
                + ", acceptUs=" + frame.acceptCore().lastMicros()
                + ", backfillUs=" + frame.backfill().lastMicros()
                + ", diagnosticsUs=" + frame.diagnostics().lastMicros()
                + "}";
    }

    public record Snapshot(
            long loadingHiddenMillis,
            long rtTraceMillis,
            long firstPresentMillis,
            long firstCompleteRtFrameMillis,
            long rtActiveMillis,
            long stableLowFpsSampleMillis,
            double stableLowFps,
            int stableLowFpsWindowFrames,
            int discardedActiveBoundaryIntervals,
            List<ActiveFrameSample> stableActiveFrameSamples
    ) {
        public Snapshot {
            if (discardedActiveBoundaryIntervals < 0) {
                throw new IllegalArgumentException("discardedActiveBoundaryIntervals must not be negative");
            }
            stableActiveFrameSamples = stableActiveFrameSamples == null
                    ? List.of()
                    : List.copyOf(stableActiveFrameSamples);
        }

        public Snapshot(
                long loadingHiddenMillis,
                long rtTraceMillis,
                long firstPresentMillis,
                long firstCompleteRtFrameMillis,
                long rtActiveMillis
        ) {
            this(
                    loadingHiddenMillis,
                    rtTraceMillis,
                    firstPresentMillis,
                    firstCompleteRtFrameMillis,
                    rtActiveMillis,
                    UNSET,
                    Double.NaN,
                    0,
                    0,
                    List.of()
            );
        }

        public Snapshot(
                long loadingHiddenMillis,
                long rtTraceMillis,
                long firstPresentMillis,
                long firstCompleteRtFrameMillis,
                long rtActiveMillis,
                long stableLowFpsSampleMillis,
                double stableLowFps,
                int stableLowFpsWindowFrames
        ) {
            this(
                    loadingHiddenMillis,
                    rtTraceMillis,
                    firstPresentMillis,
                    firstCompleteRtFrameMillis,
                    rtActiveMillis,
                    stableLowFpsSampleMillis,
                    stableLowFps,
                    stableLowFpsWindowFrames,
                    0,
                    List.of()
            );
        }

        String asLogFragment() {
            return "T_loading_hidden=" + loadingHiddenMillis
                    + ", T_rt_trace=" + rtTraceMillis
                    + ", T_first_present=" + firstPresentMillis
                    + ", T_first_complete_rt_frame=" + firstCompleteRtFrameMillis
                    + ", T_rt_active=" + rtActiveMillis
                    + ", T_stable_low_fps_sample=" + stableLowFpsSampleMillis
                    + ", stableLowFps=" + String.format(Locale.ROOT, "%.1f", stableLowFps)
                    + ", stableLowFpsWindowFrames=" + stableLowFpsWindowFrames
                    + ", discardedActiveBoundaryIntervals=" + discardedActiveBoundaryIntervals
                    + ", stableActiveFrameSamples=" + stableActiveFrameSamples;
        }

        public String loadingReleaseContractReason() {
            if (loadingHiddenMillis == UNSET) {
                return "missingLoadingHidden";
            }
            if (rtTraceMillis == UNSET) {
                return "missingRtTrace";
            }
            if (firstPresentMillis == UNSET) {
                return "missingFirstPresent";
            }
            if (firstCompleteRtFrameMillis == UNSET) {
                return "missingFirstCompleteRtFrame";
            }
            if (rtActiveMillis == UNSET) {
                return "missingRtActive";
            }
            if (rtTraceMillis > firstCompleteRtFrameMillis) {
                return "rtTraceAfterFirstCompleteRtFrame";
            }
            if (firstCompleteRtFrameMillis > firstPresentMillis) {
                return "firstCompleteRtFrameAfterFirstPresent";
            }
            if (firstPresentMillis > loadingHiddenMillis) {
                return "firstPresentAfterLoadingHidden";
            }
            if (firstCompleteRtFrameMillis > loadingHiddenMillis) {
                return "firstCompleteRtFrameAfterLoadingHidden";
            }
            if (rtActiveMillis > loadingHiddenMillis) {
                return "rtActiveAfterLoadingHidden";
            }
            return "";
        }

        public String stableLowFpsContractReason() {
            if (stableLowFpsSampleMillis == UNSET || !Double.isFinite(stableLowFps)) {
                return "missingStableLowFpsSample";
            }
            if (rtActiveMillis == UNSET || stableLowFpsSampleMillis < rtActiveMillis) {
                return "stableLowFpsBeforeRtActive";
            }
            if (stableLowFpsWindowFrames < STABLE_ACTIVE_FRAME_SAMPLES) {
                return "stableLowFpsWindowTooShort";
            }
            if (stableLowFps <= 10.0D) {
                return "stableLowFpsAtOrBelow10";
            }
            return "";
        }
    }

    record ActiveFrameSample(double fps, long frameMillis) {
        ActiveFrameSample {
            if (!Double.isFinite(fps) || fps <= 0.0D || frameMillis <= 0L) {
                throw new IllegalArgumentException("active frame sample must have a positive FPS and interval");
            }
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%.1ffps/%dms", fps, frameMillis);
        }
    }
}
