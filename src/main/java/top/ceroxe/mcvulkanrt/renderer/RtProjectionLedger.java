package top.ceroxe.mcvulkanrt.renderer;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Render-thread-confined, bounded readiness ledger for the RT projection boundary.
 *
 * <p>Every unrepresentable captured semantic makes the current frame ineligible for RT
 * presentation. Rejections are counted by cause instead of retaining command history or source
 * payloads, which keeps diagnostics useful without recreating the old unbounded transaction path.</p>
 */
public final class RtProjectionLedger {
    /** Reasons why a captured command cannot yet become an exact RendererAPI RT input. */
    public enum Rejection {
        UNSUPPORTED_TEXTURE_FORMAT,
        OWNED_CONTENT_UNAVAILABLE,
        UNSUPPORTED_TRANSFER,
        UNSUPPORTED_RENDER_PASS,
        SPIRV_COMPILATION_UNAVAILABLE,
        SPIRV_COMPILATION_FAILED,
        SHADER_INTERFACE_UNREPRESENTABLE,
        PRIMITIVE_UNREPRESENTABLE,
        MATERIAL_UNREPRESENTABLE,
        PROVIDER_CAPABILITY_MISSING,
        RESOURCE_NOT_RESIDENT,
        COMMAND_EXECUTION_UNCONFIRMED,
        PRESENTATION_UNCONFIRMED
    }

    private final EnumMap<Rejection, Long> rejected = new EnumMap<>(Rejection.class);
    private final EnumMap<Rejection, Long> currentRejected = new EnumMap<>(Rejection.class);
    private final EnumMap<Rejection, String> currentDetails = new EnumMap<>(Rejection.class);
    private long accepted;
    private boolean currentFrameComplete = true;

    /** Starts a bounded readiness window without discarding lifetime diagnostics. */
    public void beginFrame() {
        currentFrameComplete = true;
        currentRejected.clear();
        currentDetails.clear();
    }

    /** Records one captured semantic that has been proven representable by the active projection. */
    public void accepted() {
        accepted = Math.incrementExact(accepted);
    }

    /** Records one explicit lossless-projection rejection. No rejection is silently downgraded. */
    public void rejected(Rejection reason) {
        rejected(reason, null);
    }

    /** Records a bounded first-cause detail for the current frame without retaining payloads. */
    public void rejected(Rejection reason, String detail) {
        Rejection nonNullReason = Objects.requireNonNull(reason, "reason");
        rejected.merge(nonNullReason, 1L, Math::addExact);
        currentRejected.merge(nonNullReason, 1L, Math::addExact);
        if (detail != null && !detail.isBlank()) {
            currentDetails.putIfAbsent(nonNullReason, detail.length() <= 512
                    ? detail : detail.substring(0, 512));
        }
        currentFrameComplete = false;
    }

    /** Produces an immutable readiness result without retaining source identities or payloads. */
    public Snapshot snapshot() {
        return new Snapshot(accepted, Map.copyOf(rejected));
    }

    /** Returns only the current frame's fail-closed status; counters remain lifetime diagnostics. */
    public FrameSnapshot frameSnapshot() {
        return new FrameSnapshot(currentFrameComplete, Map.copyOf(currentRejected), Map.copyOf(currentDetails));
    }

    /** Immutable aggregate suitable for HUD/readiness diagnostics. */
    public record Snapshot(long accepted, Map<Rejection, Long> rejected) {
        public Snapshot {
            if (accepted < 0L) throw new IllegalArgumentException("accepted cannot be negative");
            rejected = Map.copyOf(Objects.requireNonNull(rejected, "rejected"));
            for (Map.Entry<Rejection, Long> entry : rejected.entrySet()) {
                Objects.requireNonNull(entry.getKey(), "rejection reason");
                if (entry.getValue() == null || entry.getValue() <= 0L) {
                    throw new IllegalArgumentException("rejection count must be positive");
                }
            }
        }

        /** A frame is eligible only if no observed semantic was rejected. */
        public boolean complete() {
            return rejected.isEmpty();
        }

        /** Fails closed rather than permitting a partial RT world to be presented. */
        public void requireComplete() {
            if (!complete()) {
                throw new IllegalStateException("RT projection is incomplete: " + rejected);
            }
        }
    }

    public record FrameSnapshot(boolean complete, Map<Rejection, Long> rejected, Map<Rejection, String> details) {
        public FrameSnapshot {
            rejected = Map.copyOf(Objects.requireNonNull(rejected, "rejected"));
            details = Map.copyOf(Objects.requireNonNull(details, "details"));
        }

        public void requireComplete() {
            if (!complete) throw new IllegalStateException("current RT projection is incomplete: "
                    + rejected + " details=" + details);
        }
    }
}
