package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.mcvulkanrt.integration.authority.RtDependencyStamp;
import top.ceroxe.mcvulkanrt.integration.authority.RtSectionContentView;

import java.util.Objects;

/**
 * Narrow G5 façade. Section capture owns halo/pool rules; actor capture and diagnostics have
 * separate owners so this class never grows into registry, compiler or submission authority.
 */
public final class RtSnapshotFactory {
    private final RtSnapshotAuthority authority;
    private final RtSnapshotSource source;
    private final RtSnapshotEpochSource epochSource;
    private final RtSectionSnapshotPool pool;
    private final RtSectionCaptureWriter sectionWriter = new RtSectionCaptureWriter();
    private final RtSnapshotGateDiagnostics diagnostics;
    private final RtActorSnapshotCapturer actors;

    public RtSnapshotFactory(RtSnapshotAuthority authority, RtSnapshotSource source) {
        this(
                authority,
                source,
                RtSnapshotEpochSource.fixedZero(),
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
        this.authority = Objects.requireNonNull(authority, "authority");
        this.source = Objects.requireNonNull(source, "source");
        this.epochSource = Objects.requireNonNull(epochSource, "epochSource");
        pool = new RtSectionSnapshotPool(sectionPoolCapacity);
        diagnostics = new RtSnapshotGateDiagnostics(traceCapacity);
        actors = new RtActorSnapshotCapturer(authority, source, epochSource, diagnostics);
    }

    public RtSnapshotCaptureResult<RtSectionSnapshot> captureSection(long sectionKey) {
        long started = System.nanoTime();
        long ticket = diagnostics.beginAttempt();
        if (ticket == 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, 0L, sectionKey, null,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        if (!diagnostics.enterOwnerThread()) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, null,
                    RtSnapshotCaptureStatus.WRONG_THREAD, started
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
        try {
            before = authority.recordView(RtAuthorityRecordKind.SECTION, sectionKey);
            RtSectionContentView content = authority.sectionContentView(sectionKey);
            if (!active(before) || content == null || !content.ready()
                    || before.generation() != content.recordGeneration()
                    || before.ownerGeneration() != content.chunkGeneration()) {
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.NOT_READY, started
                );
            }
            dependencyStamp = authority.captureDependencyStamp(sectionKey);
            if (dependencyStamp == null) {
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.NOT_READY, started
                );
            }
            originEpoch = epochSource.originEpoch();
        } catch (Throwable authorityFailure) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, null,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
        }
        if (originEpoch < 0L) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.INVALID_SOURCE, started
            );
        }
        RtSectionSnapshotPool.Slot slot = pool.acquire(ticket);
        if (slot == null) {
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.BACKPRESSURE, started
            );
        }

        try {
            // From acquire until the successful return, this scope owns the slot. Every exception
            // from the live copy, post-copy authority validation or stamp construction returns it.
            sectionWriter.begin(slot, sectionKey, ticket);
            try {
                source.captureSection(sectionKey, sectionWriter);
                sectionWriter.finish();
            } catch (IllegalArgumentException | IllegalStateException sourceContractFailure) {
                sectionWriter.abort();
                release(slot, ticket);
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                        RtSnapshotCaptureStatus.INVALID_SOURCE, started
                );
            }

            RtAuthorityRecordView after = authority.recordView(RtAuthorityRecordKind.SECTION, sectionKey);
            if (!before.equals(after)
                    || epochSource.originEpoch() != originEpoch
                    || !authority.validateDependencyStamp(dependencyStamp)) {
                release(slot, ticket);
                return diagnostics.rejected(
                        RtAuthorityRecordKind.SECTION, ticket, sectionKey, after,
                        RtSnapshotCaptureStatus.STALE, started
                );
            }

            RtResourceSnapshot resources = new RtResourceSnapshot(
                    originEpoch,
                    dependencyStamp.geometryResourceEpoch(),
                    dependencyStamp.materialResourceEpoch(),
                    dependencyStamp.renderConfigEpoch()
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
            return RtSnapshotCaptureResult.captured(snapshot);
        } catch (Throwable captureFailure) {
            sectionWriter.abort();
            release(slot, ticket);
            return diagnostics.rejected(
                    RtAuthorityRecordKind.SECTION, ticket, sectionKey, before,
                    RtSnapshotCaptureStatus.SOURCE_FAILURE, started
            );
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

    void release(RtSectionSnapshotPool.Slot slot, long leaseToken) {
        diagnostics.release(pool, slot, leaseToken);
    }

    private static boolean active(RtAuthorityRecordView view) {
        return view != null && view.state() == RtAuthorityRecordState.ACTIVE
                && view.levelEpoch() > 0L && view.generation() > 0L;
    }
}
