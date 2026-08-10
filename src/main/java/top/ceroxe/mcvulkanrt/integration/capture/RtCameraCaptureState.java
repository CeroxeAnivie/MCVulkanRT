package top.ceroxe.mcvulkanrt.integration.capture;

/**
 * Frame-scoped camera admission and diagnostics for capture-first replay.
 *
 * <p>Minecraft can expose an initialized camera one extraction before its FOV yields a finite
 * projection. That first incomplete sample is deferred, never repaired with a guessed FOV. Once a
 * finite camera has been accepted, every later malformed sample is a contract rejection. In both
 * cases the current frame has no camera, so a consumer cannot accidentally replay the last valid
 * frame's camera with new geometry.
 */
final class RtCameraCaptureState {
    private long attempts;
    private long accepted;
    private long deferredNotInitialized;
    private long deferredNonFiniteMatrix;
    private long rejected;
    private long rejectedShape;
    private long rejectedPosition;
    private long rejectedMatrix;
    private long rejectedConstruction;
    private String firstIssueDetail;
    private RtRenderIrCamera latest;
    private long latestFrame = -1L;

    void deferNotInitialized(long frameSequence) {
        deferredNotInitialized = increment(deferredNotInitialized);
        recordFirstIssue("deferred:notInitialized", frameSequence);
        invalidate();
    }

    boolean capture(float[] viewProjection, double x, double y, double z, long frameSequence) {
        attempts = increment(attempts);
        if (viewProjection == null || viewProjection.length != 16) {
            reject(RejectReason.SHAPE, -1, frameSequence);
            return false;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            int axis = !Double.isFinite(x) ? 0 : (!Double.isFinite(y) ? 1 : 2);
            reject(RejectReason.POSITION_NON_FINITE, axis, frameSequence);
            return false;
        }
        for (int index = 0; index < viewProjection.length; index++) {
            if (!Float.isFinite(viewProjection[index])) {
                if (accepted == 0L) {
                    deferredNonFiniteMatrix = increment(deferredNonFiniteMatrix);
                    recordFirstIssue("deferred:matrixNonFinite[index=" + index + "]", frameSequence);
                    invalidate();
                } else {
                    reject(RejectReason.MATRIX_NON_FINITE, index, frameSequence);
                }
                return false;
            }
        }
        try {
            latest = new RtRenderIrCamera(viewProjection, x, y, z);
            latestFrame = frameSequence;
            accepted = increment(accepted);
            return true;
        } catch (IllegalArgumentException invalidCamera) {
            // This remains a distinct bucket so future RtRenderIrCamera invariants cannot become
            // an opaque rejection even though today's preflight makes this branch unreachable.
            reject(RejectReason.CONSTRUCTION, -1, frameSequence);
            return false;
        }
    }

    RtRenderIrCamera current(long frameSequence) {
        return latestFrame == frameSequence ? latest : null;
    }

    boolean hasCurrent(long frameSequence) {
        return latestFrame == frameSequence;
    }

    Diagnostics diagnostics(long frameSequence) {
        return new Diagnostics(
                attempts, accepted, deferredNotInitialized, deferredNonFiniteMatrix,
                rejected, rejectedShape, rejectedPosition, rejectedMatrix,
                rejectedConstruction, firstIssueDetail, hasCurrent(frameSequence)
        );
    }

    void reset() {
        attempts = 0L;
        accepted = 0L;
        deferredNotInitialized = 0L;
        deferredNonFiniteMatrix = 0L;
        rejected = 0L;
        rejectedShape = 0L;
        rejectedPosition = 0L;
        rejectedMatrix = 0L;
        rejectedConstruction = 0L;
        firstIssueDetail = null;
        latest = null;
        latestFrame = -1L;
    }

    private void reject(RejectReason reason, int detailIndex, long frameSequence) {
        rejected = increment(rejected);
        switch (reason) {
            case SHAPE -> rejectedShape = increment(rejectedShape);
            case POSITION_NON_FINITE -> rejectedPosition = increment(rejectedPosition);
            case MATRIX_NON_FINITE -> rejectedMatrix = increment(rejectedMatrix);
            case CONSTRUCTION -> rejectedConstruction = increment(rejectedConstruction);
        }
        String detail = "rejected:" + reason.logName;
        if (detailIndex >= 0) detail += "[index=" + detailIndex + "]";
        recordFirstIssue(detail, frameSequence);
        invalidate();
    }

    private void invalidate() {
        latestFrame = -1L;
    }

    private void recordFirstIssue(String detail, long frameSequence) {
        if (firstIssueDetail == null) firstIssueDetail = detail + "@frame=" + frameSequence;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private enum RejectReason {
        SHAPE("shape"),
        POSITION_NON_FINITE("positionNonFinite"),
        MATRIX_NON_FINITE("matrixNonFinite"),
        CONSTRUCTION("construction");

        private final String logName;

        RejectReason(String logName) {
            this.logName = logName;
        }
    }

    record Diagnostics(
            long attempts,
            long accepted,
            long deferredNotInitialized,
            long deferredNonFiniteMatrix,
            long rejected,
            long rejectedShape,
            long rejectedPosition,
            long rejectedMatrix,
            long rejectedConstruction,
            String firstIssueDetail,
            boolean current
    ) {
    }
}
