package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtVisualOutputGate;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverControlState;

/** Pure visual-output policy; it owns no renderer, Vulkan, or Minecraft state. */
final class RendererPresentationPolicy {
    private static final String RENDER_REPLACEMENT_ENABLED_PROPERTY = "mcvulkanrt.renderReplacement.enabled";
    private static final boolean DEFAULT_RENDER_REPLACEMENT_ENABLED = true;
    private static final String VISUAL_OUTPUT_MIN_STABLE_FRAMES_PROPERTY =
            "mcvulkanrt.visualOutput.minStableFrames";
    private static final String VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES_PROPERTY =
            "mcvulkanrt.visualOutput.maxTransientUnreadyFrames";
    private static final int DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES = 3;
    private static final int DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES = 2;

    private RendererPresentationPolicy() {
    }

    static RtTakeoverControlState createTakeoverControlState() {
        return new RtTakeoverControlState(
                positiveIntProperty(
                        VISUAL_OUTPUT_MIN_STABLE_FRAMES_PROPERTY,
                        DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES
                ),
                nonNegativeIntProperty(
                        VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES_PROPERTY,
                        DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES
                )
        );
    }

    static RtVisualOutputGate.Decision postVanillaPresentationDecision(
            RtVisualOutputGate.Decision visualDecision
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        return RtVisualOutputGate.Decision
                .rejected("postVanillaPresentationDisabled", visualDecision.sceneDecision())
                .withStabilityDecision(visualDecision.stabilityDecision());
    }

    static boolean renderReplacementDecisionAllowsPresentation(
            RtVisualOutputGate.Decision visualDecision
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        String sceneReason = visualDecision.sceneDecision().reason();
        return visualDecision.accepted()
                && visualDecision.sceneDecision().accepted()
                && (RtSceneReadiness.READY_REASON.equals(sceneReason)
                || RtForegroundSectionEpoch.READY_REASON.equals(sceneReason));
    }

    static RtVisualOutputGate.Decision visualDecisionWithStability(
            RtVisualOutputGate.Decision visualDecision,
            top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate.Decision strictSceneDecision,
            RtVisualStabilityTracker.Decision stabilityDecision
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        Objects.requireNonNull(strictSceneDecision, "strictSceneDecision");
        Objects.requireNonNull(stabilityDecision, "stabilityDecision");
        if (!visualDecision.accepted()) {
            return visualDecision.withStabilityDecision(stabilityDecision);
        }
        if (!stabilityDecision.accepted()) {
            return RtVisualOutputGate.Decision.rejected(stabilityDecision.reason(), strictSceneDecision)
                    .withStabilityDecision(stabilityDecision);
        }
        return visualDecision.withStabilityDecision(stabilityDecision);
    }

    static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame
    ) {
        return renderReplacementAllowsFreshSharedRefresh(
                visualDecision,
                sharedFrameSequence,
                expectedFrameStateSequence,
                committedReplacementFrame,
                false
        );
    }

    static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame,
            boolean completedForegroundCompatible
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        if (renderReplacementDecisionAllowsPresentation(visualDecision)
                || sharedFrameSequence < 0L
                || !RtPresentationBridge.sharedFrameFreshEnough(sharedFrameSequence, expectedFrameStateSequence)) {
            return false;
        }
        if (completedForegroundCompatible && completedForegroundRefreshAllowed(visualDecision)) {
            return true;
        }
        return committedReplacementFrame && visualDecisionIsStrictReadyFreshnessWait(visualDecision);
    }

    private static boolean completedForegroundRefreshAllowed(RtVisualOutputGate.Decision visualDecision) {
        String sceneReason = visualDecision.sceneDecision().reason();
        String decisionReason = visualDecision.reason();
        return !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(decisionReason)
                && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(decisionReason)
                && !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(sceneReason)
                && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(sceneReason);
    }

    private static boolean visualDecisionIsStrictReadyFreshnessWait(
            RtVisualOutputGate.Decision visualDecision
    ) {
        if (!visualDecision.sceneDecision().accepted()
                || !RtSceneReadiness.READY_REASON.equals(visualDecision.sceneDecision().reason())) {
            return false;
        }
        String reason = visualDecision.reason();
        return RtVisualStabilityTracker.WAITING_FOR_STABLE_READY_FRAMES_REASON.equals(reason)
                || RtVisualStabilityTracker.WAITING_FOR_FRESH_FRAME_REASON.equals(reason);
    }

    static boolean renderReplacementEnabled() {
        String configured = System.getProperty(RENDER_REPLACEMENT_ENABLED_PROPERTY);
        return configured == null || configured.isBlank() || !"false".equalsIgnoreCase(configured)
                ? DEFAULT_RENDER_REPLACEMENT_ENABLED
                : false;
    }

    static boolean renderReplacementFailClosedEnabled() {
        return true;
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static int nonNegativeIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed >= 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
