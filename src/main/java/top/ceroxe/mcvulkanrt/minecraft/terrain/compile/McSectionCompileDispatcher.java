package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McBacklogOfferOutcome;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McBacklogOfferResult;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McCompileRequestBacklog;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McSectionCompileRequest;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncOwner;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;

import java.util.Objects;

/**
 * Owner-thread handoff between bounded source backlog and fixed worker ownership.
 *
 * <p>This type owns only the ownership transition. It neither issues tickets nor compiles source.
 * Every capacity loss is converted to a Vanilla resync request before the displaced source becomes
 * unreachable. A failed worker submission is restored to the backlog, closing the poll/submit loss
 * window that otherwise makes a known rendering failure impossible to repair deterministically.</p>
 */
public final class McSectionCompileDispatcher {
    private final McCompileRequestBacklog<McSectionSnapshotSource> backlog;
    private final McSectionCompileExecutor executor;
    private final McTerrainResyncOwner resyncOwner;

    public McSectionCompileDispatcher(
            McCompileRequestBacklog<McSectionSnapshotSource> backlog,
            McSectionCompileExecutor executor,
            McTerrainResyncOwner resyncOwner
    ) {
        this.backlog = Objects.requireNonNull(backlog, "backlog");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.resyncOwner = Objects.requireNonNull(resyncOwner, "resyncOwner");
    }

    /** Offers one exact CFR source generation and immediately accounts for any displaced owner. */
    public McBacklogOfferOutcome offer(McSectionCompileRequest<McSectionSnapshotSource> request) {
        McBacklogOfferResult<McSectionSnapshotSource> result = backlog.offer(request);
        accountDisplacement(result);
        return result.outcome();
    }

    /** Transfers at most {@code maxSubmissions}; workers and the owner never wait for each other. */
    public McSectionCompileDispatchReport pump(int maxSubmissions) {
        if (maxSubmissions <= 0) {
            throw new IllegalArgumentException("dispatch budget must be positive");
        }
        int submitted = 0;
        while (submitted < maxSubmissions) {
            if (backlog.size() == 0) {
                return report(submitted, McSectionCompileDispatchStop.BACKLOG_DRAINED);
            }
            if (executor.isShutdown()) {
                return report(submitted, McSectionCompileDispatchStop.EXECUTOR_SHUTDOWN);
            }
            if (executor.availableSubmissionSlots() == 0) {
                return report(submitted, McSectionCompileDispatchStop.EXECUTOR_SATURATED);
            }
            McSectionCompileRequest<McSectionSnapshotSource> request = backlog.poll();
            if (request == null) {
                return report(submitted, McSectionCompileDispatchStop.BACKLOG_DRAINED);
            }
            McSectionCompileSubmission outcome = executor.trySubmit(request);
            if (outcome == McSectionCompileSubmission.ACCEPTED) {
                submitted++;
                continue;
            }

            // The same owner performs capacity check, poll, and submit; saturation/shutdown cannot
            // normally appear between them. Restore first anyway, so even an executor regression
            // remains repairable and inspectable instead of dropping Minecraft source ownership.
            McBacklogOfferResult<McSectionSnapshotSource> restored = backlog.offer(request);
            if (restored.outcome() != McBacklogOfferOutcome.ENQUEUED) {
                accountDisplacement(restored);
                throw new IllegalStateException(
                        "compile request could not be restored after worker rejection: "
                                + restored.outcome()
                );
            }
            McSectionCompileDispatchStop stop = outcome == McSectionCompileSubmission.SHUTDOWN
                    ? McSectionCompileDispatchStop.EXECUTOR_SHUTDOWN
                    : McSectionCompileDispatchStop.EXECUTOR_SATURATED;
            return report(submitted, stop);
        }
        McSectionCompileDispatchStop stop = backlog.size() == 0
                ? McSectionCompileDispatchStop.BACKLOG_DRAINED
                : McSectionCompileDispatchStop.BUDGET_EXHAUSTED;
        return report(submitted, stop);
    }

    public int backlogSize() {
        return backlog.size();
    }

    private void accountDisplacement(McBacklogOfferResult<McSectionSnapshotSource> result) {
        McTerrainResyncCause cause = switch (result.outcome()) {
            case EVICTED_BACKGROUND_RESYNC_REQUIRED -> McTerrainResyncCause.BACKLOG_EVICTION;
            case REJECTED_RESYNC_REQUIRED -> McTerrainResyncCause.BACKLOG_REJECTION;
            case ENQUEUED, REPLACED_SUPERSEDED -> null;
        };
        if (cause != null) {
            resyncOwner.request(
                    result.displacedRequest().ticket().sectionRevision().sectionKey(),
                    cause
            );
        }
    }

    private McSectionCompileDispatchReport report(
            int submitted,
            McSectionCompileDispatchStop stop
    ) {
        return new McSectionCompileDispatchReport(submitted, backlog.size(), stop);
    }
}
