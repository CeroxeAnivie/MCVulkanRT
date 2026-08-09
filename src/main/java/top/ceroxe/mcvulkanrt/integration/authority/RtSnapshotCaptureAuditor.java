package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;

/**
 * G5-only single-writer consumer that proves real Minecraft snapshot capture without installing
 * the G6/G7 semantic or compiler owners. Work and retained sampled keys are both strictly bounded.
 */
final class RtSnapshotCaptureAuditor {
    static final int DEFAULT_TARGET_CAPTURES = 64;
    private static final int MAX_READY_SCANS_PER_TICK = 64;
    private static final long MAX_PREFLIGHT_NANOS_PER_TICK = 500_000L;

    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory snapshots;
    private final RtSectionCapturePreflight preflight = new RtSectionCapturePreflight();
    private final long[] capturedSectionKeys;

    private int capturedSectionCount;
    private long readyHints;
    private long duplicateHints;
    private long emptySections;
    private long preflightNotReady;
    private long preflightBlocked;
    private long captureAttempts;
    private long captured;
    private long captureNotReady;
    private long captureBackpressure;
    private long captureStale;
    private long invalidSource;
    private long sourceFailures;
    private long wrongThread;
    private long closedAttempts;
    private long contentChecksum;
    private boolean gateFailed;

    RtSnapshotCaptureAuditor(RtAuthorityRegistry registry, RtSnapshotFactory snapshots) {
        this(registry, snapshots, DEFAULT_TARGET_CAPTURES);
    }

    RtSnapshotCaptureAuditor(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            int targetCaptures
    ) {
        if (registry == null || snapshots == null) {
            throw new NullPointerException("G5 snapshot audit owners");
        }
        if (targetCaptures <= 0 || targetCaptures > 256) {
            throw new IllegalArgumentException("G5 capture target must be within [1, 256]");
        }
        this.registry = registry;
        this.snapshots = snapshots;
        capturedSectionKeys = new long[targetCaptures];
    }

    void maintain() {
        if (gateFailed || targetReached()) return;
        long started = System.nanoTime();
        for (int scanned = 0; scanned < MAX_READY_SCANS_PER_TICK; scanned++) {
            if (scanned != 0 && System.nanoTime() - started >= MAX_PREFLIGHT_NANOS_PER_TICK) return;
            long sectionKey = registry.pollReadySection();
            if (sectionKey == RtReadySectionQueue.EMPTY) return;
            readyHints++;
            if (alreadyCaptured(sectionKey)) {
                duplicateHints++;
                continue;
            }

            snapshots.preflightSection(sectionKey, preflight);
            RtSectionCaptureAdmission admission = preflight.admission();
            switch (admission) {
                case EMPTY_SECTION -> emptySections++;
                case NOT_READY, AWAITING_AUTHORITY_DRAIN -> {
                    preflightNotReady++;
                    requeueOrFail(sectionKey);
                    return;
                }
                case BLOCKED_RESOURCE_GENERATION -> {
                    // Startup resource publication is transient. Preserve the exact hint and stop
                    // this tick instead of spinning on the same Section or losing it.
                    preflightBlocked++;
                    requeueOrFail(sectionKey);
                    return;
                }
                case BLOCKED_FLUID_ASSETS, BLOCKED_AMBIENT_OCCLUSION,
                        BLOCKED_ANIMATION_CLOCK, BLOCKED_ORIGIN_PRECISION -> preflightBlocked++;
                case INVALID_SOURCE -> {
                    invalidSource++;
                    gateFailed = true;
                    return;
                }
                case SOURCE_FAILURE -> {
                    sourceFailures++;
                    gateFailed = true;
                    return;
                }
                case CAPTURE_REQUIRED -> {
                    capture(sectionKey);
                    return; // At most one full 20^3 live read can affect a client tick.
                }
            }
        }
    }

    RtSnapshotCaptureAuditSnapshot snapshot() {
        return new RtSnapshotCaptureAuditSnapshot(
                capturedSectionKeys.length,
                readyHints, duplicateHints, emptySections, preflightNotReady, preflightBlocked,
                captureAttempts, captured, captureNotReady, captureBackpressure, captureStale,
                invalidSource, sourceFailures, wrongThread, closedAttempts, contentChecksum,
                targetReached(), gateFailed
        );
    }

    private void capture(long sectionKey) {
        captureAttempts++;
        RtSnapshotCaptureResult<RtSectionSnapshot> result = snapshots.captureSection(sectionKey);
        switch (result.status()) {
            case CAPTURED -> {
                RtSectionSnapshot snapshot = result.snapshot();
                try (snapshot) {
                    long sample = snapshot.stamp().dependencyStamp().fingerprint();
                    sample = mix(sample, snapshot.stamp().recordGeneration());
                    sample = mix(sample, snapshot.blockEntityCount());
                    if (!snapshot.emptyCenter()) {
                        sample = mix(sample, snapshot.blockStateId(0, 0, 0));
                        sample = mix(sample, snapshot.fluidStateId(0, 0, 0));
                        sample = mix(sample, snapshot.packedLight(0, 0, 0));
                        sample = mix(sample, Float.floatToRawIntBits(
                                snapshot.shadeBrightness(0, 0, 0)));
                        sample = mix(sample, snapshot.modelSeed(0, 0, 0));
                    }
                    contentChecksum = mix(contentChecksum, sample);
                } catch (RuntimeException invalidSnapshot) {
                    invalidSource++;
                    gateFailed = true;
                    return;
                }
                capturedSectionKeys[capturedSectionCount++] = sectionKey;
                captured++;
            }
            case NOT_READY -> {
                captureNotReady++;
                requeueOrFail(sectionKey);
            }
            case STALE -> {
                captureStale++;
                requeueOrFail(sectionKey);
            }
            case BACKPRESSURE -> {
                // This isolated consumer closes each lease before returning. Backpressure means
                // the supposedly exclusive pool has leaked ownership.
                captureBackpressure++;
                gateFailed = true;
            }
            case INVALID_SOURCE -> {
                invalidSource++;
                gateFailed = true;
            }
            case SOURCE_FAILURE -> {
                sourceFailures++;
                gateFailed = true;
            }
            case WRONG_THREAD -> {
                wrongThread++;
                gateFailed = true;
            }
            case CLOSED -> {
                closedAttempts++;
                gateFailed = true;
            }
        }
    }

    private boolean alreadyCaptured(long sectionKey) {
        for (int index = 0; index < capturedSectionCount; index++) {
            if (capturedSectionKeys[index] == sectionKey) return true;
        }
        return false;
    }

    private void requeueOrFail(long sectionKey) {
        if (!registry.requeueReadySection(sectionKey)) gateFailed = true;
    }

    private boolean targetReached() {
        return captured >= capturedSectionKeys.length;
    }

    private static long mix(long state, long value) {
        long mixed = state ^ value + 0x9e37_79b9_7f4a_7c15L + (state << 6) + (state >>> 2);
        return Long.rotateLeft(mixed, 17);
    }
}
