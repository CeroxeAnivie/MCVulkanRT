package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;
import java.util.Set;

/** Selects the next CPU-recorded BLAS page that may enter the ordered Vulkan queue. */
final class RtSectionAsyncSubmissionSelector {
    private RtSectionAsyncSubmissionSelector() {
    }

    static int select(
            RtSectionAsyncBuildInventory inventory,
            long viewRevision,
            Set<SectionKey> preferredSections,
            Set<SectionKey> interactiveSections,
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending
    ) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(preferredSections, "preferredSections");
        Objects.requireNonNull(interactiveSections, "interactiveSections");
        if (viewRevision < 0L) {
            throw new IllegalArgumentException("viewRevision must not be negative");
        }

        /*
         * A completed mutation page is the first preemption boundary after the
         * current native FIFO page. It must not wait behind camera streaming
         * work merely because both pages intersect the broad foreground set.
         */
        for (int index = 0; index < inventory.recordingBatchCount(); index++) {
            RtPendingSectionBlasRecording recording = inventory.recordingAt(index);
            if (!recording.isDone() || recording.activePreferredSectionCount(interactiveSections) == 0) {
                continue;
            }
            int activeForegroundSections = recording.activePreferredSectionCount(preferredSections);
            if (shouldSubmit(
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    activeForegroundSections
            )) {
                return index;
            }
        }

        for (int index = 0; index < inventory.recordingBatchCount(); index++) {
            RtPendingSectionBlasRecording recording = inventory.recordingAt(index);
            if (!recording.isDone()) {
                continue;
            }
            int activeForegroundSections = recording.activePreferredSectionCount(preferredSections);
            boolean submit = shouldSubmit(
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    activeForegroundSections
            );
            recording.recordSubmissionDecision(
                    viewRevision,
                    preferredSections,
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    activeForegroundSections,
                    submit
            );
            if (submit) {
                return index;
            }
        }
        return -1;
    }

    static boolean shouldSubmit(
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending,
            int activeForegroundSections
    ) {
        if (activeForegroundSections < 0) {
            throw new IllegalArgumentException("activeForegroundSections must not be negative");
        }
        return !foregroundGateActive(
                authoritativeViewEstablished,
                foregroundCoverageIncomplete,
                firstWorldFrontPending
        ) || activeForegroundSections > 0;
    }

    static boolean foregroundGateActive(
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending
    ) {
        return !authoritativeViewEstablished || foregroundCoverageIncomplete || firstWorldFrontPending;
    }
}
