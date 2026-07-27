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

    RtDependencyStamp captureDependencyStamp(long centerSectionKey);

    boolean validateDependencyStamp(RtDependencyStamp stamp);

    RtContentTrackerSnapshot contentSnapshot();
}
