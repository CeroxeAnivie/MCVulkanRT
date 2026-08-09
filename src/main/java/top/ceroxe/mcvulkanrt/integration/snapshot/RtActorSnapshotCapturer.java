package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.mcvulkanrt.integration.authority.RtContentTrackerSnapshot;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

/** Entity/BE immutable-copy owner; Section pool and neighborhood rules remain separate. */
final class RtActorSnapshotCapturer {
    private final RtSnapshotAuthority authority;
    private final RtSnapshotSource source;
    private final RtSnapshotEpochSource epochSource;
    private final RtAssetResourceSource assetResourceSource;
    private final RtSnapshotGateDiagnostics diagnostics;

    RtActorSnapshotCapturer(
            RtSnapshotAuthority authority,
            RtSnapshotSource source,
            RtSnapshotEpochSource epochSource,
            RtAssetResourceSource assetResourceSource,
            RtSnapshotGateDiagnostics diagnostics
    ) {
        this.authority = authority;
        this.source = source;
        this.epochSource = epochSource;
        this.assetResourceSource = assetResourceSource;
        this.diagnostics = diagnostics;
    }

    RtSnapshotCaptureResult<RtEntitySnapshot> captureEntity(int entityId) {
        long key = Integer.toUnsignedLong(entityId);
        long started = System.nanoTime();
        long ticket = diagnostics.beginAttempt();
        RtSnapshotCaptureResult<RtEntitySnapshot> admission = preflight(
                RtAuthorityRecordKind.ENTITY, ticket, key, started
        );
        if (admission != null) return admission;
        if (entityId < 0) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, null,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        RtAuthorityRecordView before;
        RtContentTrackerSnapshot contentBefore;
        long originEpoch;
        RtAssetResourceGeneration assetResources;
        try {
            before = authority.recordView(RtAuthorityRecordKind.ENTITY, key);
            contentBefore = authority.contentSnapshot();
            originEpoch = epochSource.originEpoch();
            assetResources = assetResourceSource.current();
        } catch (RuntimeException authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, null,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (!active(before)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.NOT_READY, started
            );
        }
        if (originEpoch < 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        if (!matches(contentBefore, assetResources)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.NOT_READY, started
            );
        }
        RtEntitySnapshotData data;
        try {
            data = source.captureEntity(entityId);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        } catch (RuntimeException failure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (data == null) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        if (!validEntity(data, before)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        RtContentTrackerSnapshot contentAfter;
        RtAuthorityRecordView after;
        long originEpochAfter;
        RtAssetResourceGeneration assetResourcesAfter;
        try {
            contentAfter = authority.contentSnapshot();
            after = authority.recordView(RtAuthorityRecordKind.ENTITY, key);
            originEpochAfter = epochSource.originEpoch();
            assetResourcesAfter = assetResourceSource.current();
        } catch (RuntimeException authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (!before.equals(after) || originEpoch < 0L || originEpochAfter != originEpoch
                || !sameResourceEpochs(contentBefore, contentAfter)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, after,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        if (assetResourcesAfter != assetResources) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.ENTITY, ticket, key, after,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        RtSnapshotTaskStamp stamp = actorStamp(
                ticket, before, originEpoch, contentBefore, assetResources
        );
        RtEntitySnapshot snapshot = new RtEntitySnapshot(stamp, data);
        diagnostics.captured(ticket, before.kind(), key, before, 0L, started);
        return RtSnapshotCaptureResult.captured(snapshot);
    }

    RtSnapshotCaptureResult<RtBlockEntitySnapshot> captureBlockEntity(long blockPos) {
        long started = System.nanoTime();
        long ticket = diagnostics.beginAttempt();
        RtSnapshotCaptureResult<RtBlockEntitySnapshot> admission = preflight(
                RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, started
        );
        if (admission != null) return admission;
        RtAuthorityRecordView before;
        RtContentTrackerSnapshot contentBefore;
        long originEpoch;
        RtAssetResourceGeneration assetResources;
        try {
            before = authority.recordView(RtAuthorityRecordKind.BLOCK_ENTITY, blockPos);
            contentBefore = authority.contentSnapshot();
            originEpoch = epochSource.originEpoch();
            assetResources = assetResourceSource.current();
        } catch (RuntimeException authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, null,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (!active(before)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.NOT_READY, started
            );
        }
        if (originEpoch < 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        if (!matches(contentBefore, assetResources)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.NOT_READY, started
            );
        }
        RtBlockEntitySnapshotData data;
        try {
            data = source.captureBlockEntity(blockPos);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        } catch (RuntimeException failure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (data == null) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        if (!validBlockEntity(data, before)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        RtContentTrackerSnapshot contentAfter;
        RtAuthorityRecordView after;
        long originEpochAfter;
        RtAssetResourceGeneration assetResourcesAfter;
        try {
            contentAfter = authority.contentSnapshot();
            after = authority.recordView(RtAuthorityRecordKind.BLOCK_ENTITY, blockPos);
            originEpochAfter = epochSource.originEpoch();
            assetResourcesAfter = assetResourceSource.current();
        } catch (RuntimeException authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (!before.equals(after) || originEpoch < 0L || originEpochAfter != originEpoch
                || !sameResourceEpochs(contentBefore, contentAfter)) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, after,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        if (assetResourcesAfter != assetResources) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.BLOCK_ENTITY, ticket, blockPos, after,
                    RtSnapshotCaptureStatus.STALE, started
            );
        }
        RtSnapshotTaskStamp stamp = actorStamp(
                ticket, before, originEpoch, contentBefore, assetResources
        );
        RtBlockEntitySnapshot snapshot = new RtBlockEntitySnapshot(stamp, data);
        diagnostics.captured(ticket, before.kind(), blockPos, before, 0L, started);
        return RtSnapshotCaptureResult.captured(snapshot);
    }

    private <T> RtSnapshotCaptureResult<T> preflight(
            RtAuthorityRecordKind kind,
            long ticket,
            long key,
            long started
    ) {
        if (ticket == 0L) {
            return diagnostics.rejected(
                    kind, 0L, key, null, RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        if (!diagnostics.enterOwnerThread()) {
            return diagnostics.rejected(
                    kind, ticket, key, null, RtSnapshotCaptureStatus.WRONG_THREAD, started
            );
        }
        if (diagnostics.closed()) {
            return diagnostics.rejected(
                    kind, ticket, key, null, RtSnapshotCaptureStatus.CLOSED, started
            );
        }
        return null;
    }

    private static RtSnapshotTaskStamp actorStamp(
            long ticket,
            RtAuthorityRecordView record,
            long originEpoch,
            RtContentTrackerSnapshot content,
            RtAssetResourceGeneration assetResources
    ) {
        RtResourceSnapshot resources = new RtResourceSnapshot(
                originEpoch,
                content.geometryResourceEpoch(),
                content.materialResourceEpoch(),
                content.renderConfigEpoch(),
                assetResources
        );
        return new RtSnapshotTaskStamp(
                ticket, record.kind(), record.key(), record.levelEpoch(), record.generation(),
                record.ownerGeneration(), record.lastMutationSequence(), resources, null
        );
    }

    private static boolean active(RtAuthorityRecordView view) {
        return view != null && view.state() == RtAuthorityRecordState.ACTIVE
                && view.levelEpoch() > 0L && view.generation() > 0L;
    }

    private static boolean sameResourceEpochs(
            RtContentTrackerSnapshot first,
            RtContentTrackerSnapshot second
    ) {
        return first != null && second != null
                && !first.gateFailed() && !second.gateFailed()
                && first.geometryResourceEpoch() == second.geometryResourceEpoch()
                && first.materialResourceEpoch() == second.materialResourceEpoch()
                && first.assetResourceGeneration() == second.assetResourceGeneration()
                && first.renderConfigEpoch() == second.renderConfigEpoch();
    }

    private static boolean matches(
            RtContentTrackerSnapshot content,
            RtAssetResourceGeneration assetResources
    ) {
        return content != null && assetResources != null
                && content.assetResourceGeneration() == assetResources.generation();
    }

    private static boolean validBlockEntity(
            RtBlockEntitySnapshotData data,
            RtAuthorityRecordView record
    ) {
        if (data.typeId() != record.typeId() || data.blockStateId() < 0) return false;
        try {
            RtPackedLight.requireVanilla(data.packedLight());
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean validEntity(RtEntitySnapshotData data, RtAuthorityRecordView record) {
        if (data.typeId() != record.typeId()
                || data.uuidMost() != record.uuidMost() || data.uuidLeast() != record.uuidLeast()
                || !Double.isFinite(data.x()) || !Double.isFinite(data.y()) || !Double.isFinite(data.z())
                || !Float.isFinite(data.yaw()) || !Float.isFinite(data.pitch())
                || !Double.isFinite(data.boundsMinX()) || !Double.isFinite(data.boundsMinY())
                || !Double.isFinite(data.boundsMinZ()) || !Double.isFinite(data.boundsMaxX())
                || !Double.isFinite(data.boundsMaxY()) || !Double.isFinite(data.boundsMaxZ())
                || data.boundsMinX() > data.boundsMaxX()
                || data.boundsMinY() > data.boundsMaxY()
                || data.boundsMinZ() > data.boundsMaxZ()) return false;
        try {
            RtPackedLight.requireVanilla(data.packedLight());
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
