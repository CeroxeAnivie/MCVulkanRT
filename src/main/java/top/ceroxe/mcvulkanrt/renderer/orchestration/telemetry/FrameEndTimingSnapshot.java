package top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry;

import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import java.util.Objects;

/** Immutable diagnostics-only view of renderer frame-end stages. */
public record FrameEndTimingSnapshot(
        RtPresentationBridge.TimingSnapshot total, RtPresentationBridge.TimingSnapshot telemetry,
        RtPresentationBridge.TimingSnapshot drain, RtPresentationBridge.TimingSnapshot acceptCore,
        RtPresentationBridge.TimingSnapshot remember, RtPresentationBridge.TimingSnapshot logGate,
        RtPresentationBridge.TimingSnapshot backfill, RtPresentationBridge.TimingSnapshot diagnostics
) {
    public FrameEndTimingSnapshot {
        total = Objects.requireNonNull(total, "total"); telemetry = Objects.requireNonNull(telemetry, "telemetry");
        drain = Objects.requireNonNull(drain, "drain"); acceptCore = Objects.requireNonNull(acceptCore, "acceptCore");
        remember = Objects.requireNonNull(remember, "remember"); logGate = Objects.requireNonNull(logGate, "logGate");
        backfill = Objects.requireNonNull(backfill, "backfill"); diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }
    public String overlayFragment() { return "frameEnd " + total.lastMicros() + " us | drain " + drain.lastMicros() + " us | rtAccept " + acceptCore.lastMicros() + " us | remember " + remember.lastMicros() + " us | logGate " + logGate.lastMicros() + " us | backfill " + backfill.lastMicros() + " us | diag " + diagnostics.lastMicros() + " us"; }
    public String asLogFragment() { return "frameEndTiming{" + total.asLogFragment() + ", " + telemetry.asLogFragment() + ", " + drain.asLogFragment() + ", " + acceptCore.asLogFragment() + ", " + remember.asLogFragment() + ", " + logGate.asLogFragment() + ", " + backfill.asLogFragment() + ", " + diagnostics.asLogFragment() + "}"; }
}
