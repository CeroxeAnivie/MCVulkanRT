package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.mcvulkanrt.integration.authority.RtContentTrackerSnapshot;
import top.ceroxe.mcvulkanrt.integration.authority.RtDependencyStamp;
import top.ceroxe.mcvulkanrt.integration.authority.RtSectionContentView;

/** Narrow G4 read/validation port consumed by G5; it exposes no mutable registry state. */
public interface RtSnapshotAuthority {
    RtAuthorityRecordView recordView(RtAuthorityRecordKind kind, long key);

    RtSectionContentView sectionContentView(long sectionKey);

    /**
     * Fills the caller-owned primitive preflight without constructing the 27-neighbor stamp.
     * Production authorities override this method so the G7 hint path allocates nothing.
     */
    default void preflightSectionAuthority(long sectionKey, RtSectionCapturePreflight result) {
        result.reset(sectionKey);
        RtAuthorityRecordView record = recordView(RtAuthorityRecordKind.SECTION, sectionKey);
        RtSectionContentView content = sectionContentView(sectionKey);
        if (record == null || content == null || !content.ready()
                || record.state() != top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState.ACTIVE
                || record.generation() != content.recordGeneration()
                || record.ownerGeneration() != content.chunkGeneration()) {
            return;
        }
        RtContentTrackerSnapshot tracker = contentSnapshot();
        result.set(
                snapshotAdmissionBlocked()
                        ? RtSectionCaptureAdmission.AWAITING_AUTHORITY_DRAIN
                        : RtSectionCaptureAdmission.CAPTURE_REQUIRED,
                sectionKey, record.levelEpoch(), record.generation(),
                content.geometryInputRevision(), tracker.assetResourceGeneration(),
                tracker.renderConfigEpoch()
        );
    }

    RtDependencyStamp captureDependencyStamp(long centerSectionKey);

    /** True while unrelated ordered G3/G4 debt prevents any exact dependency-stamp capture. */
    default boolean snapshotAdmissionBlocked() {
        return false;
    }

    boolean validateDependencyStamp(RtDependencyStamp stamp);

    RtContentTrackerSnapshot contentSnapshot();
}
