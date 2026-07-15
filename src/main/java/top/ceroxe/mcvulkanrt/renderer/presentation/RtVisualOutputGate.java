package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;

import java.util.Objects;

/**
 * Separates RTCore validation from replacing the user's world view.
 *
 * <p>VulkanMod, Sodium, and Iris all treat world presentation as a complete
 * renderer contract: render targets, section visibility, terrain layers, sky,
 * translucent phases, and final composition have to agree before vanilla output
 * can be hidden. MCVulkanRT is not there yet, so the production path keeps RT
 * frames diagnostic-only unless an explicit visual experiment flag is present.</p>
 */
public final class RtVisualOutputGate {
    static final String VISUAL_EXPERIMENTAL_ENABLED_PROPERTY =
            "mcvulkanrt.visualOutput.experimental.enabled";

    private RtVisualOutputGate() {
    }

    public static Decision evaluate(String path, RtScenePresentationGate.Decision sceneDecision) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(sceneDecision, "sceneDecision");
        if (!experimentalVisualOutputEnabled()) {
            return Decision.rejected("visualOutputExperimentalDisabled", sceneDecision);
        }
        if (!sceneDecision.accepted()) {
            return Decision.rejected(sceneDecision.reason(), sceneDecision);
        }
        return Decision.accepted(sceneDecision.reason(), sceneDecision);
    }

    public static boolean experimentalVisualOutputEnabled() {
        return Boolean.getBoolean(VISUAL_EXPERIMENTAL_ENABLED_PROPERTY)
                || RendererCore.renderReplacementEnabled();
    }

    public record Decision(
            boolean accepted,
            String reason,
            RtScenePresentationGate.Decision sceneDecision,
            RtVisualStabilityTracker.Decision stabilityDecision
    ) {
        public Decision {
            reason = Objects.requireNonNull(reason, "reason");
            sceneDecision = Objects.requireNonNull(sceneDecision, "sceneDecision");
        }

        public static Decision accepted(String reason, RtScenePresentationGate.Decision sceneDecision) {
            return new Decision(true, reason, sceneDecision, null);
        }

        public static Decision rejected(String reason, RtScenePresentationGate.Decision sceneDecision) {
            return new Decision(false, reason, sceneDecision, null);
        }

        public Decision withStabilityDecision(RtVisualStabilityTracker.Decision stabilityDecision) {
            return new Decision(accepted, reason, sceneDecision, stabilityDecision);
        }

        public String asLogFragment() {
            return "rtVisualOutputGate{accepted=" + accepted
                    + ", reason=" + reason
                    + ", experimentalVisualOutput=" + experimentalVisualOutputEnabled()
                    + ", " + sceneDecision.asLogFragment()
                    + (stabilityDecision == null ? "" : ", " + stabilityDecision.asLogFragment())
                    + "}";
        }
    }
}
