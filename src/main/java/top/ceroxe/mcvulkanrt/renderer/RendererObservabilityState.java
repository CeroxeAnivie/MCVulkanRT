package top.ceroxe.mcvulkanrt.renderer;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;

/**
 * Mutable renderer-side observability state.
 *
 * <p>Frame orchestration mutates these counters, but it does not own their
 * storage. Keeping the counters together makes reset, snapshot and future JFR
 * publication changes auditable without mixing them into render decisions.</p>
 */
final class RendererObservabilityState {
    final AtomicLong observedFrameEnds = new AtomicLong();
    final AtomicLong loggedRtCoreFrameUpdates = new AtomicLong();
    final AtomicLong loggedRtFrameSnapshots = new AtomicLong();
    final AtomicLong lastLoggedRtFrameSnapshotSequence = new AtomicLong(-1L);
    final AtomicLong loggedRtRuntimeActivity = new AtomicLong();
    final AtomicLong nextSuccessorEvidenceLogNanos = new AtomicLong();
    final AtomicLong lastLoggedRtRuntimeDispatches = new AtomicLong();
    final AtomicLong lastLoggedRtRuntimePendingPolls = new AtomicLong();
    final AtomicLong loggedPresentationFrames = new AtomicLong();
    final AtomicLong lastLoggedPresentationBlits = new AtomicLong();
    final AtomicLong lastLoggedPresentationFailures = new AtomicLong();
    final AtomicLong renderReplacementAttempts = new AtomicLong();
    final AtomicLong renderReplacementFrames = new AtomicLong();
    final AtomicLong currentWorldRenderReplacementFrames = new AtomicLong();
    final AtomicLong failClosedRenderReplacementFrames = new AtomicLong();
    final AtomicLong clearedFailClosedRenderReplacementFrames = new AtomicLong();
    final AtomicLong heldRenderReplacementFrames = new AtomicLong();
    final AtomicLong deferredPreTakeoverRenderReplacementFrames = new AtomicLong();
    final AtomicLong failedFailClosedRenderReplacementClears = new AtomicLong();
    final AtomicLong vanillaFallbackRenderReplacementFrames = new AtomicLong();
    final AtomicLong failedSuccessfulRenderReplacementCallbacks = new AtomicLong();
    final AtomicLong skippedRenderReplacementDisabled = new AtomicLong();
    final AtomicLong skippedRenderReplacementMissingSnapshot = new AtomicLong();
    final AtomicLong skippedRenderReplacementSceneNotReady = new AtomicLong();
    final AtomicLong skippedRenderReplacementPresentation = new AtomicLong();
    final AtomicLong deferredMinecraftPresentationSequence = new AtomicLong(-1L);
    final AtomicLong skippedPresentationSceneNotReady = new AtomicLong();
    final AtomicLong skippedPostVanillaPresentation = new AtomicLong();
    final AtomicLong skippedInvalidFrameEndAccepts = new AtomicLong();
    final AtomicLong loggedSceneGateSkips = new AtomicLong();
    final AtomicBoolean vulkanCapabilityProbeScheduled = new AtomicBoolean();
    final AtomicBoolean minecraftGpuInteropProbeLogged = new AtomicBoolean();
    final AtomicBoolean minecraftGpuInteropFallbackProbeLogged = new AtomicBoolean();
    final AtomicBoolean openGlExternalMemoryInteropCandidate = new AtomicBoolean();
    final AtomicBoolean openGlExternalMemoryInteropProbeStarted = new AtomicBoolean();
    final AtomicBoolean openGlExternalMemoryInteropProbeLogged = new AtomicBoolean();
    final AtomicBoolean openGlExternalSemaphoreInteropProbeStarted = new AtomicBoolean();
    final AtomicBoolean openGlExternalSemaphoreInteropProbeLogged = new AtomicBoolean();
    final AtomicReference<VulkanRtCapabilityProbe.Result> vulkanRtCapability = new AtomicReference<>();
    final AtomicReference<VulkanRtCapabilityProbe.Result> pendingRenderThreadCapability = new AtomicReference<>();
}
