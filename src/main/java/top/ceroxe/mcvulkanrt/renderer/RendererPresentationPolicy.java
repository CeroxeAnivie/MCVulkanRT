package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtVisualOutputGate;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;

/** Pure visual-output policy; it owns no renderer, Vulkan, or Minecraft state. */
final class RendererPresentationPolicy {
    private static final String RENDER_REPLACEMENT_ENABLED_PROPERTY = "mcvulkanrt.renderReplacement.enabled";
    private static final boolean DEFAULT_RENDER_REPLACEMENT_ENABLED = true;

    private RendererPresentationPolicy() {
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
}
