package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.mcvulkanrt.integration.authority.RtDependencyStamp;
import top.ceroxe.mcvulkanrt.integration.authority.RtSectionContentView;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

import java.util.Objects;

/**
 * Narrow G5 façade. Section capture owns halo/pool rules; actor capture and diagnostics have
 * separate owners so this class never grows into registry, compiler or submission authority.
 */
public final class RtSnapshotFactory {
    private final RtSnapshotAuthority authority;
    private final RtSnapshotSource source;
    private final RtSnapshotEpochSource epochSource;
    private final RtAssetResourceSource assetResourceSource;
    private final RtSectionSnapshotPool pool;
    private final RtSectionCaptureWriter sectionWriter = new RtSectionCaptureWriter();
    private final RtSnapshotGateDiagnostics diagnostics;
    private final RtActorSnapshotCapturer actors;

    public RtSnapshotFactory(RtSnapshotAuthority authority, RtSnapshotSource source) {
        this(
                authority,
                source,
                RtSnapshotEpochSource.fixedZero(),
                RtAssetResourceCatalog::current,
                RtSectionSnapshotPool.DEFAULT_CAPACITY,
                RtSnapshotTrace.DEFAULT_CAPACITY
        );
    }

    public RtSnapshotFactory(
            RtSnapshotAuthority authority,
            RtSnapshotSource source,
            RtSnapshotEpochSource epochSource,
            int sectionPoolCapacity,
            int traceCapacity
    ) {
        this(authority, source, epochSource, RtAssetResourceSource.unavailable(),
                sectionPoolCapacity, traceCapacity);
    }

    public RtSnapshotFactory(
            RtSnapshotAuthority authority,
            RtSnapshotSource source,
            RtSnapshotEpochSource epochSource,
            RtAssetResourceSource assetResourceSource,
            int sectionPoolCapacity,
            int traceCapacity
    ) {
        this.authority = Objects.requireNonNull(authority, "authority");
        this.source = Objects.requireNonNull(source, "source");
        this.epochSource = Objects.requireNonNull(epochSource, "epochSource");
        this.assetResourceSource = Objects.requireNonNull(assetResourceSource, "assetResourceSource");
        pool = new RtSectionSnapshotPool(sectionPoolCapacity);
        diagnostics = new RtSnapshotGateDiagnostics(traceCapacity);
        actors = new RtActorSnapshotCapturer(
                authority, source, epochSource, assetResourceSource, diagnostics
        );
    }

    public RtSnapshotCaptureResult<RtSectionSnapshot> captureSection(long sectionKey) {
        long started = System.nanoTime();
        long ticket = diagnostics.beginAttempt();
        if (ticket == 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, 0L, sectionKey, null,
                    RtSnapshotCaptureStatus.INVALID_SOURCE,
                    RtSnapshotFailureStage.AUTHORITY, 0L, started
            );
        }
        if (!diagnostics.enterOwnerThread()) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, null,
                    RtSnapshotCaptureStatus.WRONG_THREAD,
                    RtSnapshotFailureStage.AUTHORITY, 0L, started
            );
        }
        if (diagnostics.closed()) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, null,
                    RtSnapshotCaptureStatus.CLOSED, started
            );
        }

        RtAuthorityRecordView before;
        RtDependencyStamp dependencyStamp;
        long originEpoch;
        RtAssetResourceGeneration assetResources;
        try {
            before = authority.recordView(RtAuthorityRecordKind.SECTION, sectionKey);
            RtSectionContentView content = authority.sectionContentView(sectionKey);
            if (!active(before) || content == null || !content.ready()
                    || before.generation() != content.recordGeneration()
                    || before.ownerGeneration() != content.chunkGeneration()) {
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.NOT_READY,
                        RtSnapshotFailureStage.AUTHORITY, 0L, started
                );
            }
            dependencyStamp = authority.captureDependencyStamp(sectionKey);
            if (dependencyStamp == null) {
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.NOT_READY,
                        RtSnapshotFailureStage.AUTHORITY, 0L, started
                );
            }
            originEpoch = epochSource.originEpoch();
            assetResources = assetResourceSource.current();
        } catch (RuntimeException authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, null,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE,
                    RtSnapshotFailureStage.AUTHORITY, 0L, started
            );
        }
        if (originEpoch < 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE,
                    RtSnapshotFailureStage.RESOURCE_GENERATION,
                    dependencyStamp.fingerprint(), started
            );
        }
        if (assetResources == null
                || assetResources.generation() != dependencyStamp.assetResourceGeneration()) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.NOT_READY,
                    RtSnapshotFailureStage.RESOURCE_GENERATION,
                    dependencyStamp.fingerprint(), started
            );
        }
        RtSectionSnapshotPool.Slot slot = pool.acquire(ticket);
        if (slot == null) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.BACKPRESSURE,
                    RtSnapshotFailureStage.NONE, dependencyStamp.fingerprint(), started
            );
        }

        try {
            // From acquire until the successful return, this scope owns the slot. Every exception
            // from the live copy, post-copy authority validation or stamp construction returns it.
            sectionWriter.begin(slot, sectionKey, ticket);
            try {
                source.captureSection(sectionKey, assetResources, sectionWriter);
                sectionWriter.finish();
            } catch (RtSnapshotSourceException sourceFailure) {
                sectionWriter.abort();
                release(slot, ticket);
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.SOURCE_FAILURE, sourceFailure.stage(),
                        dependencyStamp.fingerprint(), started
                );
            } catch (IllegalArgumentException | IllegalStateException sourceContractFailure) {
                sectionWriter.abort();
                release(slot, ticket);
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.INVALID_SOURCE,
                        RtSnapshotFailureStage.POST_VALIDATION,
                        dependencyStamp.fingerprint(), started
                );
            }

            RtAuthorityRecordView after = authority.recordView(RtAuthorityRecordKind.SECTION, sectionKey);
            if (!before.equals(after)
                    || epochSource.originEpoch() != originEpoch
                    || assetResourceSource.current() != assetResources
                    || !authority.validateDependencyStamp(dependencyStamp)) {
                release(slot, ticket);
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, after,
                        RtSnapshotCaptureStatus.STALE,
                        RtSnapshotFailureStage.POST_VALIDATION,
                        dependencyStamp.fingerprint(), started
                );
            }

            RtResourceSnapshot resources = new RtResourceSnapshot(
                    originEpoch,
                    dependencyStamp.geometryResourceEpoch(),
                    dependencyStamp.materialResourceEpoch(),
                    dependencyStamp.renderConfigEpoch(),
                    assetResources
            );
            RtSnapshotTaskStamp stamp = new RtSnapshotTaskStamp(
                    ticket, RtAuthorityRecordKind.SECTION, sectionKey,
                    before.levelEpoch(), before.generation(), before.ownerGeneration(),
                    before.lastMutationSequence(), resources, dependencyStamp
            );
            RtSectionSnapshot snapshot = new RtSectionSnapshot(this, slot, ticket, stamp);
            diagnostics.captured(
                    ticket, RtAuthorityRecordKind.SECTION, sectionKey,
                    before, dependencyStamp.fingerprint(), started
            );
            return RtSnapshotCaptureResult.captured(snapshot, dependencyStamp.fingerprint());
        } catch (RuntimeException captureFailure) {
            sectionWriter.abort();
            release(slot, ticket);
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE,
                    RtSnapshotFailureStage.POST_VALIDATION,
                    dependencyStamp.fingerprint(), started
            );
        } catch (Error fatalFailure) {
            sectionWriter.abort();
            release(slot, ticket);
            throw fatalFailure;
        }
    }

    /**
     * Performs semantic admission before acquiring a pool slot or copying live light/tint data.
     * The full capture repeats authority validation so a mutation between these calls can only
     * become NOT_READY/STALE, never an incorrectly published snapshot.
     */
    public RtSectionCapturePreflight preflightSection(
            long sectionKey,
            RtSectionCapturePreflight result
    ) {
        Objects.requireNonNull(result, "result");
        result.reset(sectionKey);
        if (!diagnostics.enterOwnerThread() || diagnostics.closed()) {
            result.set(RtSectionCaptureAdmission.INVALID_SOURCE, sectionKey, 0L, 0L, 0L, 0L, 0L);
            return result;
        }
        try {
            authority.preflightSectionAuthority(sectionKey, result);
            if (result.admission() != RtSectionCaptureAdmission.CAPTURE_REQUIRED) {
                return result;
            }
            RtAssetResourceGeneration resources = assetResourceSource.current();
            if (resources == null
                    || resources.generation() != result.assetResourceGeneration()) {
                result.reset(sectionKey);
                return result;
            }
            RtSectionCaptureAdmission admission = Objects.requireNonNull(
                    source.preflightSection(sectionKey, resources),
                    "Section preflight verdict"
            );
            result.set(
                    admission, sectionKey, result.levelEpoch(), result.recordGeneration(),
                    result.geometryInputRevision(), result.assetResourceGeneration(),
                    result.renderConfigEpoch()
            );
            return result;
        } catch (RuntimeException failure) {
            result.set(RtSectionCaptureAdmission.SOURCE_FAILURE, sectionKey, 0L, 0L, 0L, 0L, 0L);
            return result;
        }
    }

    public RtSnapshotCaptureResult<RtEntitySnapshot> captureEntity(int entityId) {
        return actors.captureEntity(entityId);
    }

    public RtSnapshotCaptureResult<RtBlockEntitySnapshot> captureBlockEntity(long blockPos) {
        return actors.captureBlockEntity(blockPos);
    }

    public RtSnapshotFactorySnapshot snapshot() {
        return diagnostics.snapshot(pool);
    }

    public RtSnapshotTraceEntry traceEntry(long sequence) {
        return diagnostics.traceEntry(sequence);
    }

    /** Stops new captures. Active worker leases must already be closed by the caller's join gate. */
    public void close() {
        diagnostics.close(pool);
    }

    /** Restricted cleanup used only after JVM shutdown has stopped Minecraft callbacks. */
    public void closeFromShutdownHook() {
        diagnostics.closeFromShutdownHook(pool);
    }

    void release(RtSectionSnapshotPool.Slot slot, long leaseToken) {
        diagnostics.release(pool, slot, leaseToken);
    }

    private static boolean active(RtAuthorityRecordView view) {
        return view != null && view.state() == RtAuthorityRecordState.ACTIVE
                && view.levelEpoch() > 0L && view.generation() > 0L;
    }
}
