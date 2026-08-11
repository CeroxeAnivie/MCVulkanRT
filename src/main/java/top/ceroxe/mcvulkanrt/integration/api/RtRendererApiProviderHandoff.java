package top.ceroxe.mcvulkanrt.integration.api;

import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/**
 * Single-writer handoff from the G4 API translator to the G5 Provider lane.
 *
 * <p>The translator's cache advances when it constructs a delta. That delta therefore cannot be
 * discarded after construction: a later delta may refer to resources introduced by it. This
 * owner keeps exactly one immutable transaction in retry state and forbids the translator from
 * advancing while the Provider has not confirmed the previous transaction. Provider calls remain
 * non-blocking for the caller; completion is observed by {@link #pump()}.</p>
 */
final class RtRendererApiProviderHandoff implements AutoCloseable {
    private final RtSceneApplyGateway gateway;

    private SceneTransaction retryTransaction;
    private SceneTransaction inFlightTransaction;
    private RtSceneApplyGateway.ApplyTicket inFlightTicket;
    private State state = State.IDLE;
    private RtLifecycleFailureCode lastFailureCode = RtLifecycleFailureCode.NONE;
    private String lastFailureDetail = "none";
    private long admissionAttempts;
    private long admittedTransactions;
    private long completedTransactions;
    private long retriedTransactions;
    private long rejectedNotReady;
    private long rejectedQueueFull;
    private long lastCompletedRevision = -1L;
    private boolean closed;

    RtRendererApiProviderHandoff(RtSceneApplyGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** True while the translator must retain its source request instead of producing a new delta. */
    boolean blocksTranslation() {
        return closed || state == State.BLOCKED || retryTransaction != null || inFlightTicket != null;
    }

    /** Enqueues one transaction without waiting for Provider or GPU work. */
    HandoffResult submit(RtApiSceneTranslation translation) {
        Objects.requireNonNull(translation, "translation");
        if (!translation.passed()) {
            return block(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    "cannot hand off blocked G4 translation: " + translation.detail());
        }
        if (closed) return HandoffResult.blocked(RtLifecycleFailureCode.CLOSED, "handoff is closed");
        pump();
        if (state == State.BLOCKED) return HandoffResult.blocked(lastFailureCode, lastFailureDetail);
        if (blocksTranslation()) {
            return HandoffResult.waiting("previous transaction has not completed");
        }
        retryTransaction = translation.transaction();
        return pump();
    }

    /** Retries transient admission and observes asynchronous completion; never waits. */
    HandoffResult pump() {
        if (closed) return HandoffResult.blocked(RtLifecycleFailureCode.CLOSED, "handoff is closed");
        if (state == State.BLOCKED) return HandoffResult.blocked(lastFailureCode, lastFailureDetail);

        HandoffResult completion = observeInFlight();
        if (completion != null) return completion;
        if (inFlightTicket != null) return HandoffResult.waiting("provider transaction is in flight");
        if (retryTransaction == null) {
            state = State.IDLE;
            return HandoffResult.idle();
        }

        SceneTransaction transaction = retryTransaction;
        admissionAttempts = increment(admissionAttempts);
        RtSceneApplyGateway.ApplyTicket ticket;
        try {
            ticket = Objects.requireNonNull(gateway.apply(transaction), "scene apply ticket");
        } catch (Throwable failure) {
            return block(RtLifecycleFailureCode.COMMAND_FAILED, detail(failure));
        }
        if (!ticket.accepted()) {
            RtLifecycleFailureCode rejection = ticket.rejection();
            if (rejection == RtLifecycleFailureCode.NOT_READY) {
                rejectedNotReady = increment(rejectedNotReady);
                state = State.WAITING_PROVIDER;
                return HandoffResult.waiting("provider is not READY");
            }
            if (rejection == RtLifecycleFailureCode.COMMAND_QUEUE_FULL) {
                rejectedQueueFull = increment(rejectedQueueFull);
                state = State.WAITING_PROVIDER;
                return HandoffResult.waiting("provider command queue is full");
            }
            return block(rejection, "provider rejected scene admission: " + rejection);
        }

        retryTransaction = null;
        inFlightTransaction = transaction;
        inFlightTicket = ticket;
        admittedTransactions = increment(admittedTransactions);
        state = State.IN_FLIGHT;
        return HandoffResult.inFlight(transaction.revision());
    }

    private HandoffResult observeInFlight() {
        if (inFlightTicket == null) return null;
        boolean done;
        try {
            done = inFlightTicket.isDone();
        } catch (Throwable failure) {
            return block(RtLifecycleFailureCode.COMMAND_FAILED, detail(failure));
        }
        if (!done) return HandoffResult.waiting("provider transaction is in flight");

        RtSceneApplyGateway.ApplyTicket ticket = inFlightTicket;
        SceneTransaction transaction = inFlightTransaction;
        Throwable failure;
        RayTracingRenderer.SceneUpdateResult result;
        try {
            failure = ticket.failureNow();
            result = ticket.resultNow();
        } catch (Throwable pollingFailure) {
            return block(RtLifecycleFailureCode.COMMAND_FAILED, detail(pollingFailure));
        }
        inFlightTicket = null;
        inFlightTransaction = null;
        if (failure == null && result != null
                && result.acceptedSceneRevision() == transaction.revision()) {
            completedTransactions = increment(completedTransactions);
            lastCompletedRevision = transaction.revision();
            state = State.READY;
            return HandoffResult.completed(transaction.revision());
        }

        RtLifecycleFailureCode failureCode;
        try {
            failureCode = ticket.completionFailureCode();
        } catch (Throwable classificationFailure) {
            return block(RtLifecycleFailureCode.COMMAND_FAILED, detail(classificationFailure));
        }
        if (failureCode == RtLifecycleFailureCode.PROVIDER_BACKPRESSURE) {
            retryTransaction = transaction;
            retriedTransactions = increment(retriedTransactions);
            state = State.WAITING_PROVIDER;
            return HandoffResult.waiting("provider backpressure; retaining exact transaction");
        }
        return block(
                failureCode == RtLifecycleFailureCode.NONE
                        ? RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION : failureCode,
                failure == null ? "provider returned mismatched scene completion" : detail(failure)
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        retryTransaction = null;
        inFlightTransaction = null;
        inFlightTicket = null;
        state = State.CLOSED;
    }

    State state() {
        return state;
    }

    RtLifecycleFailureCode lastFailureCode() {
        return lastFailureCode;
    }

    String lastFailureDetail() {
        return lastFailureDetail;
    }

    long lastCompletedRevision() {
        return lastCompletedRevision;
    }

    Snapshot snapshot() {
        return new Snapshot(
                state, admissionAttempts, admittedTransactions, completedTransactions,
                retriedTransactions, rejectedNotReady, rejectedQueueFull,
                lastCompletedRevision, lastFailureCode, lastFailureDetail
        );
    }

    private HandoffResult block(RtLifecycleFailureCode code, String detail) {
        lastFailureCode = code == null || code == RtLifecycleFailureCode.NONE
                ? RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION : code;
        lastFailureDetail = detail == null || detail.isBlank() ? "provider handoff failed" : detail;
        state = State.BLOCKED;
        retryTransaction = null;
        inFlightTransaction = null;
        inFlightTicket = null;
        return HandoffResult.blocked(lastFailureCode, lastFailureDetail);
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private static String detail(Throwable failure) {
        if (failure == null) return "unknown provider failure";
        StringBuilder detail = new StringBuilder(160);
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 4 && detail.length() < 512; depth++) {
            if (depth != 0) detail.append(" <- ");
            detail.append(current.getClass().getSimpleName());
            String message = current.getMessage();
            if (message != null && !message.isBlank()) detail.append(": ").append(message);
            Throwable cause = current.getCause();
            if (cause == current) break;
            current = cause;
        }
        return detail.length() <= 512 ? detail.toString() : detail.substring(0, 512);
    }

    enum State {
        IDLE,
        WAITING_PROVIDER,
        IN_FLIGHT,
        READY,
        BLOCKED,
        CLOSED
    }

    record Snapshot(
            State state,
            long admissionAttempts,
            long admittedTransactions,
            long completedTransactions,
            long retriedTransactions,
            long rejectedNotReady,
            long rejectedQueueFull,
            long lastCompletedRevision,
            RtLifecycleFailureCode lastFailureCode,
            String lastFailureDetail
    ) {
    }

    record HandoffResult(State state, long revision, RtLifecycleFailureCode failureCode, String detail) {
        static HandoffResult idle() {
            return new HandoffResult(State.IDLE, -1L, RtLifecycleFailureCode.NONE, "idle");
        }

        static HandoffResult waiting(String detail) {
            return new HandoffResult(State.WAITING_PROVIDER, -1L, RtLifecycleFailureCode.NONE, detail);
        }

        static HandoffResult inFlight(long revision) {
            return new HandoffResult(State.IN_FLIGHT, revision, RtLifecycleFailureCode.NONE,
                    "transaction admitted");
        }

        static HandoffResult completed(long revision) {
            return new HandoffResult(State.READY, revision, RtLifecycleFailureCode.NONE,
                    "transaction completed");
        }

        static HandoffResult blocked(RtLifecycleFailureCode code, String detail) {
            return new HandoffResult(State.BLOCKED, -1L, code, detail);
        }
    }
}
