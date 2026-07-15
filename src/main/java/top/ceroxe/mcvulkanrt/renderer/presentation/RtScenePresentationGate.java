package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;

import java.util.Locale;
import java.util.Objects;

/**
 * Decides whether an RT readback is allowed to cover vanilla world rendering.
 *
 * <p>The renderer replacement path is intentionally stricter than the backend:
 * building a TLAS with a few sections is useful for diagnostics, but presenting
 * that partial world as the user's main view creates invisible chunks. This
 * gate keeps the experimental RT frame visible only after geometry streaming,
 * BLAS/TLAS updates, and a minimum foreground sanity check have converged.</p>
 */
public final class RtScenePresentationGate {
    static final String REQUIRE_SCENE_READY_PROPERTY = "mcvulkanrt.presentation.requireSceneReady";
    static final String ALLOW_STREAMING_REPLACEMENT_PROPERTY =
            "mcvulkanrt.presentation.streamingReplacement.enabled";
    static final String MIN_FOREGROUND_COVERAGE_PROPERTY = "mcvulkanrt.presentation.minForegroundCoverage";
    static final String STREAMING_MIN_FOREGROUND_COVERAGE_PROPERTY =
            "mcvulkanrt.presentation.streamingMinForegroundCoverage";
    static final String STREAMING_READY_REASON = "streamingReady";
    static final float DEFAULT_MIN_FOREGROUND_COVERAGE = 0.05F;
    static final float DEFAULT_STREAMING_MIN_FOREGROUND_COVERAGE = 0.60F;

    private RtScenePresentationGate() {
    }

    public static Decision evaluate(
            RtFrameSnapshot snapshot,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        return evaluate(
                snapshot,
                sceneReadiness,
                rendererBacklog,
                requireSceneReadyByProperty(),
                minForegroundCoverageByProperty(),
                streamingMinForegroundCoverageByProperty(),
                streamingReplacementEnabled()
        );
    }

    public static Decision evaluateVisualOutputCandidate(
            RtFrameSnapshot snapshot,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        return evaluate(
                snapshot,
                sceneReadiness,
                rendererBacklog,
                requireSceneReadyByProperty(),
                minForegroundCoverageByProperty(),
                streamingMinForegroundCoverageByProperty(),
                true
        );
    }

    public static Decision evaluate(
            RtFrameSnapshot snapshot,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean requireSceneReady,
            float minForegroundCoverage
    ) {
        return evaluate(
                snapshot,
                sceneReadiness,
                rendererBacklog,
                requireSceneReady,
                minForegroundCoverage,
                DEFAULT_STREAMING_MIN_FOREGROUND_COVERAGE,
                false
        );
    }

    public static Decision evaluate(
            RtFrameSnapshot snapshot,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean requireSceneReady,
            float minForegroundCoverage,
            float streamingMinForegroundCoverage
    ) {
        return evaluate(
                snapshot,
                sceneReadiness,
                rendererBacklog,
                requireSceneReady,
                minForegroundCoverage,
                streamingMinForegroundCoverage,
                false
        );
    }

    public static Decision evaluate(
            RtFrameSnapshot snapshot,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean requireSceneReady,
            float minForegroundCoverage,
            float streamingMinForegroundCoverage,
            boolean allowStreamingReplacement
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (!Float.isFinite(minForegroundCoverage) || minForegroundCoverage < 0.0F || minForegroundCoverage > 1.0F) {
            throw new IllegalArgumentException("minForegroundCoverage must be in range 0..1");
        }
        if (!Float.isFinite(streamingMinForegroundCoverage)
                || streamingMinForegroundCoverage < 0.0F
                || streamingMinForegroundCoverage > 1.0F) {
            throw new IllegalArgumentException("streamingMinForegroundCoverage must be in range 0..1");
        }

        float foregroundCoverage = foregroundCoverage(snapshot);
        if (!requireSceneReady) {
            return Decision.accepted("diagnosticBypass", foregroundCoverage);
        }
        if (!sceneReadiness.worldTlasReady()) {
            return Decision.rejected(RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON, foregroundCoverage);
        }
        if (!sceneReadiness.hasWorldInstances()) {
            return Decision.rejected(RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON, foregroundCoverage);
        }
        if (rendererBacklog.hasPresentationBlockingRendererWork() && !allowStreamingReplacement) {
            return Decision.rejected(RtSceneReadiness.RENDERER_BACKLOG_PENDING_REASON, foregroundCoverage);
        }
        if (rendererBacklog.hasUnaccountedRtCoverageGap(
                sceneReadiness.builtSectionInstances(),
                sceneReadiness.pendingRtSectionBuilds()
        )) {
            return Decision.rejected(RtSceneReadiness.RT_SCENE_COVERAGE_GAP_REASON, foregroundCoverage);
        }
        if (!sceneReadiness.builtRevisionIsCurrent() || sceneReadiness.hasPendingRtBuilds()) {
            return streamingDecision(
                    sceneReadiness,
                    foregroundCoverage,
                    streamingMinForegroundCoverage,
                    allowStreamingReplacement
            );
        }
        if (foregroundCoverage < minForegroundCoverage) {
            return Decision.rejected("rtFrameTooSparse", foregroundCoverage);
        }
        return Decision.accepted("ready", foregroundCoverage);
    }

    private static Decision streamingDecision(
            RtSceneReadiness sceneReadiness,
            float foregroundCoverage,
            float streamingMinForegroundCoverage,
            boolean allowStreamingReplacement
    ) {
        if (!allowStreamingReplacement) {
            if (!sceneReadiness.builtRevisionIsCurrent()) {
                return Decision.rejected(RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON, foregroundCoverage);
            }
            return Decision.rejected(sceneReadiness.pendingRtBuildBlockReason(), foregroundCoverage);
        }
        if (foregroundCoverage < streamingMinForegroundCoverage) {
            if (!sceneReadiness.builtRevisionIsCurrent()) {
                return Decision.rejected(RtSceneReadiness.WORLD_TLAS_REVISION_NOT_CURRENT_REASON, foregroundCoverage);
            }
            return Decision.rejected(sceneReadiness.pendingRtBuildBlockReason(), foregroundCoverage);
        }
        return Decision.accepted(STREAMING_READY_REASON, foregroundCoverage);
    }

    private static float foregroundCoverage(RtFrameSnapshot snapshot) {
        long pixels = (long) snapshot.width() * snapshot.height();
        if (pixels <= 0L) {
            return 0.0F;
        }
        return snapshot.foregroundPixels() / (float) pixels;
    }

    private static boolean requireSceneReadyByProperty() {
        return !"false".equalsIgnoreCase(System.getProperty(REQUIRE_SCENE_READY_PROPERTY, "true"));
    }

    public static boolean streamingReplacementEnabled() {
        return Boolean.getBoolean(ALLOW_STREAMING_REPLACEMENT_PROPERTY);
    }

    private static float minForegroundCoverageByProperty() {
        return floatProperty(MIN_FOREGROUND_COVERAGE_PROPERTY, DEFAULT_MIN_FOREGROUND_COVERAGE);
    }

    private static float streamingMinForegroundCoverageByProperty() {
        return floatProperty(STREAMING_MIN_FOREGROUND_COVERAGE_PROPERTY, DEFAULT_STREAMING_MIN_FOREGROUND_COVERAGE);
    }

    private static float floatProperty(String name, float defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            float parsed = Float.parseFloat(value);
            return Float.isFinite(parsed) && parsed >= 0.0F && parsed <= 1.0F
                    ? parsed
                    : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public record Decision(boolean accepted, String reason, float foregroundCoverage) {
        public Decision {
            reason = Objects.requireNonNull(reason, "reason");
            if (!Float.isFinite(foregroundCoverage) || foregroundCoverage < 0.0F || foregroundCoverage > 1.0F) {
                throw new IllegalArgumentException("foregroundCoverage must be in range 0..1");
            }
        }

        public static Decision accepted(String reason, float foregroundCoverage) {
            return new Decision(true, reason, foregroundCoverage);
        }

        public static Decision rejected(String reason, float foregroundCoverage) {
            return new Decision(false, reason, foregroundCoverage);
        }

        String asLogFragment() {
            return "rtScenePresentationGate{accepted=" + accepted
                    + ", reason=" + reason
                    + ", foregroundCoverage=" + String.format(Locale.ROOT, "%.4f", foregroundCoverage)
                    + "}";
        }
    }
}
