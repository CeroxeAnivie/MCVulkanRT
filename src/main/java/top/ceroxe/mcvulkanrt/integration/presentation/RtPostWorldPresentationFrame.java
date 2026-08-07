package top.ceroxe.mcvulkanrt.integration.presentation;

/** Replays only vanilla display-space phases after a successful RT world replacement. */
public interface RtPostWorldPresentationFrame {
    void mcvulkanrt$replayPostWorldPresentation();
}
