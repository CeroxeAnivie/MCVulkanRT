package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.FrameEndTimingSnapshot;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameTransactionExecutor;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.diagnostics.HardwarePressureMonitor;

import java.util.Objects;

/**
 * Immutable cross-owner evidence captured at a renderer observation boundary.
 *
 * <p>The values remain their owners' immutable snapshots. This record exists
 * to preserve their relationship for post-mortem consumers without exposing
 * those owners themselves through the global mod entrypoint.</p>
 */
public record RendererDiagnosticSnapshot(
        long captureSequence,
        long captureNanos,
        RendererState rendererState,
        RendererFrameState frameState,
        RendererTelemetry.FrameRateSnapshot frameRate,
        HardwarePressureMonitor.Snapshot hardwarePressure,
        String completedFrameAverageFps,
        String completedWindowLowFps,
        FrameEndTimingSnapshot frameEndTiming,
        RendererFrameTransactionExecutor.Snapshot frameTransaction,
        RendererUpdateLoop.BacklogSnapshot backlog,
        RtTakeoverBridgeTelemetry.Snapshot bridgeTelemetry,
        RtTakeoverBridgeTelemetry.OwnershipSnapshot bridgeOwnership,
        RtCore.Summary runtime,
        RtCore.RuntimeActivity runtimeActivity,
        RtCore.SharedFrameState sharedFrame,
        RtSceneReadiness sceneReadiness,
        RtPresentationBridge.PresentationSummary presentation,
        long renderReplacementFrames,
        long failClosedRenderReplacementFrames,
        long heldRenderReplacementFrames,
        long vanillaFallbackRenderReplacementFrames,
        long renderReplacementSceneSkips
) {
    public RendererDiagnosticSnapshot {
        if (captureSequence <= 0L) {
            throw new IllegalArgumentException("diagnostic capture sequence must be positive");
        }
        Objects.requireNonNull(rendererState, "rendererState");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(frameRate, "frameRate");
        Objects.requireNonNull(hardwarePressure, "hardwarePressure");
        completedFrameAverageFps = Objects.requireNonNull(completedFrameAverageFps, "completedFrameAverageFps");
        completedWindowLowFps = Objects.requireNonNull(completedWindowLowFps, "completedWindowLowFps");
        Objects.requireNonNull(frameEndTiming, "frameEndTiming");
        Objects.requireNonNull(frameTransaction, "frameTransaction");
        Objects.requireNonNull(backlog, "backlog");
        Objects.requireNonNull(bridgeTelemetry, "bridgeTelemetry");
        Objects.requireNonNull(bridgeOwnership, "bridgeOwnership");
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(runtimeActivity, "runtimeActivity");
        Objects.requireNonNull(sharedFrame, "sharedFrame");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        Objects.requireNonNull(presentation, "presentation");
        if (renderReplacementFrames < 0L || failClosedRenderReplacementFrames < 0L
                || heldRenderReplacementFrames < 0L || vanillaFallbackRenderReplacementFrames < 0L
                || renderReplacementSceneSkips < 0L) {
            throw new IllegalArgumentException("renderer diagnostic counters must not be negative");
        }
    }
}
