package top.ceroxe.mcvulkanrt.renderer;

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
final class RtVisualOutputGate {
    static final String VISUAL_EXPERIMENTAL_ENABLED_PROPERTY =
            "mcvulkanrt.visualOutput.experimental.enabled";

    private RtVisualOutputGate() {
    }

    static Decision evaluate(String path, RtScenePresentationGate.Decision sceneDecision) {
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

    static boolean experimentalVisualOutputEnabled() {
        return Boolean.getBoolean(VISUAL_EXPERIMENTAL_ENABLED_PROPERTY)
                || Boolean.getBoolean(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY);
    }

    record Decision(
            boolean accepted,
            String reason,
            RtScenePresentationGate.Decision sceneDecision,
            RendererCore.VisualStabilityTracker.Decision stabilityDecision
    ) {
        Decision {
            reason = Objects.requireNonNull(reason, "reason");
            sceneDecision = Objects.requireNonNull(sceneDecision, "sceneDecision");
        }

        static Decision accepted(String reason, RtScenePresentationGate.Decision sceneDecision) {
            return new Decision(true, reason, sceneDecision, null);
        }

        static Decision rejected(String reason, RtScenePresentationGate.Decision sceneDecision) {
            return new Decision(false, reason, sceneDecision, null);
        }

        Decision withStabilityDecision(RendererCore.VisualStabilityTracker.Decision stabilityDecision) {
            return new Decision(accepted, reason, sceneDecision, stabilityDecision);
        }

        String asLogFragment() {
            return "rtVisualOutputGate{accepted=" + accepted
                    + ", reason=" + reason
                    + ", experimentalVisualOutput=" + experimentalVisualOutputEnabled()
                    + ", " + sceneDecision.asLogFragment()
                    + (stabilityDecision == null ? "" : ", " + stabilityDecision.asLogFragment())
                    + "}";
        }
    }
}
