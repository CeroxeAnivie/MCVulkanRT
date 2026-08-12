package top.ceroxe.mcvulkanrt.integration.api;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/**
 * Ordered Provider scene handoff.
 *
 * <p>The scene transaction and the frame primitive batch are one causal publication. Keeping
 * more than one scene revision in flight allows a later transaction to retire a mesh while an
 * earlier primitive batch is still eligible for frame submission. RTRendererAPI correctly rejects
 * that stale reference because the mesh is absent from the active GPUScene. A single in-flight
 * transaction is therefore a correctness requirement, not a throughput tuning knob; capture
 * remains latest-wins and is coalesced above this boundary.</p>
 */
final class RtRendererApiProviderHandoff implements AutoCloseable {
    private static final int MAX_WINDOW = 1;
    private final RtSceneApplyGateway gateway;
    private final ArrayDeque<SceneTransaction> pending = new ArrayDeque<>();
    private final ArrayDeque<InFlight> inFlight = new ArrayDeque<>();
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
    private long completionSamples;
    private long completionTotalNanos;
    private long completionMaxNanos;
    private final long[] completionLatencyBuckets = new long[32];
    private boolean closed;

    RtRendererApiProviderHandoff(RtSceneApplyGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    boolean blocksTranslation() {
        return closed || state == State.BLOCKED || pending.size() + inFlight.size() >= MAX_WINDOW;
    }

    boolean isDrained() {
        return pending.isEmpty() && inFlight.isEmpty();
    }

    HandoffResult submit(RtApiSceneTranslation translation) {
        Objects.requireNonNull(translation, "translation");
        if (!translation.passed()) {
            return block(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    "cannot hand off blocked translation: " + translation.detail());
        }
        if (closed) return HandoffResult.blocked(RtLifecycleFailureCode.CLOSED, "handoff is closed");
        // Do not claim ownership when the bounded window is full.  The caller retains the
        // immutable translation and retries it after completions; otherwise the translator's
        // accepted-state snapshot would advance while this transaction disappeared.
        if (pending.size() + inFlight.size() >= MAX_WINDOW) {
            return HandoffResult.waiting(false, "Provider window is full");
        }
        pending.addLast(translation.transaction());
        HandoffResult result = pump();
        return result.withOwnedByHandoff(true);
    }

    HandoffResult pump() {
        if (closed) return HandoffResult.blocked(RtLifecycleFailureCode.CLOSED, "handoff is closed");
        if (state == State.BLOCKED) return HandoffResult.blocked(lastFailureCode, lastFailureDetail);
        observeCompletions();
        while (!pending.isEmpty() && inFlight.size() < MAX_WINDOW) {
            SceneTransaction transaction = pending.peekFirst();
            admissionAttempts++;
            RtSceneApplyGateway.ApplyTicket ticket;
            try {
                ticket = Objects.requireNonNull(gateway.apply(transaction), "scene apply ticket");
            } catch (Throwable failure) {
                return block(RtLifecycleFailureCode.COMMAND_FAILED, detail(failure));
            }
            if (!ticket.accepted()) {
                RtLifecycleFailureCode rejection = ticket.rejection();
                if (rejection == RtLifecycleFailureCode.NOT_READY) {
                    rejectedNotReady++;
                    state = State.WAITING_PROVIDER;
                return HandoffResult.waiting(true, "Provider is not READY");
                }
                if (rejection == RtLifecycleFailureCode.COMMAND_QUEUE_FULL) {
                    rejectedQueueFull++;
                    state = State.WAITING_PROVIDER;
                    return HandoffResult.waiting(true, "Provider command queue is full");
                }
                return block(rejection, "Provider rejected scene admission: " + rejection);
            }
            pending.removeFirst();
            inFlight.addLast(new InFlight(transaction, ticket, System.nanoTime()));
            admittedTransactions++;
        }
        state = pending.isEmpty() && inFlight.isEmpty() ? State.READY
                : pending.isEmpty() ? State.IN_FLIGHT : State.WAITING_PROVIDER;
        return state == State.READY
                ? HandoffResult.completed(lastCompletedRevision)
                : HandoffResult.inFlight(inFlight.isEmpty() ? -1L : inFlight.peekLast().transaction.revision());
    }

    private void observeCompletions() {
        for (Iterator<InFlight> iterator = inFlight.iterator(); iterator.hasNext();) {
            InFlight current = iterator.next();
            boolean done;
            try {
                done = current.ticket.isDone();
            } catch (Throwable failure) {
                block(RtLifecycleFailureCode.COMMAND_FAILED, detail(failure));
                return;
            }
            if (!done) continue;
            Throwable failure = current.ticket.failureNow();
            RayTracingRenderer.SceneUpdateResult result = current.ticket.resultNow();
            iterator.remove();
            if (failure == null && result != null
                    && result.acceptedSceneRevision() == current.transaction.revision()) {
                completedTransactions++;
                lastCompletedRevision = Math.max(lastCompletedRevision, current.transaction.revision());
                recordCompletionLatency(System.nanoTime() - current.admittedNanos);
                continue;
            }
            RtLifecycleFailureCode code = current.ticket.completionFailureCode();
            if (code == RtLifecycleFailureCode.PROVIDER_BACKPRESSURE) {
                pending.addFirst(current.transaction);
                retriedTransactions++;
            } else {
                block(code == RtLifecycleFailureCode.NONE
                                ? RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION : code,
                        failure == null ? "Provider returned mismatched completion" : detail(failure));
                return;
            }
        }
    }

    @Override public void close() {
        closed = true;
        pending.clear();
        inFlight.clear();
        state = State.CLOSED;
    }

    State state() { return state; }
    long lastCompletedRevision() { return lastCompletedRevision; }

    Snapshot snapshot() {
        return new Snapshot(state, admissionAttempts, admittedTransactions, completedTransactions,
                retriedTransactions, rejectedNotReady, rejectedQueueFull, lastCompletedRevision,
                lastFailureCode, lastFailureDetail, completionSamples, completionTotalNanos,
                completionMaxNanos, percentileNanos(0.50D), percentileNanos(0.95D));
    }

    private void recordCompletionLatency(long elapsedNanos) {
        long bounded = Math.max(0L, elapsedNanos);
        completionSamples++;
        completionTotalNanos = saturatingAdd(completionTotalNanos, bounded);
        completionMaxNanos = Math.max(completionMaxNanos, bounded);
        int bucket = bounded == 0L ? 0 : 63 - Long.numberOfLeadingZeros(bounded);
        completionLatencyBuckets[Math.min(bucket, completionLatencyBuckets.length - 1)]++;
    }

    private long percentileNanos(double percentile) {
        if (completionSamples == 0L) return -1L;
        long rank = Math.max(1L, (long) Math.ceil(completionSamples * percentile));
        long seen = 0L;
        for (int index = 0; index < completionLatencyBuckets.length; index++) {
            seen = saturatingAdd(seen, completionLatencyBuckets[index]);
            if (seen >= rank) return index == 0 ? 0L : 1L << index;
        }
        return Long.MAX_VALUE;
    }

    private static long saturatingAdd(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        return left + right;
    }

    private HandoffResult block(RtLifecycleFailureCode code, String detail) {
        lastFailureCode = code == null || code == RtLifecycleFailureCode.NONE
                ? RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION : code;
        lastFailureDetail = detail == null || detail.isBlank() ? "Provider handoff failed" : detail;
        state = State.BLOCKED;
        pending.clear();
        return HandoffResult.blocked(lastFailureCode, lastFailureDetail);
    }

    private static String detail(Throwable failure) {
        if (failure == null) return "unknown provider failure";
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    private record InFlight(SceneTransaction transaction, RtSceneApplyGateway.ApplyTicket ticket,
                            long admittedNanos) { }

    enum State { IDLE, WAITING_PROVIDER, IN_FLIGHT, READY, BLOCKED, CLOSED }

    record Snapshot(State state, long admissionAttempts, long admittedTransactions,
                    long completedTransactions, long retriedTransactions, long rejectedNotReady,
                    long rejectedQueueFull, long lastCompletedRevision,
                    RtLifecycleFailureCode lastFailureCode, String lastFailureDetail,
                    long completionSamples, long completionTotalNanos, long completionMaxNanos,
                    long completionP50Nanos, long completionP95Nanos) { }

    record HandoffResult(State state, long revision, RtLifecycleFailureCode failureCode,
                         String detail, boolean ownedByHandoff) {
        HandoffResult withOwnedByHandoff(boolean value) {
            return value == ownedByHandoff ? this
                    : new HandoffResult(state, revision, failureCode, detail, value);
        }
        static HandoffResult waiting(boolean ownedByHandoff, String detail) {
            return new HandoffResult(State.WAITING_PROVIDER, -1L, RtLifecycleFailureCode.NONE,
                    detail, ownedByHandoff);
        }
        static HandoffResult inFlight(long revision) {
            return new HandoffResult(State.IN_FLIGHT, revision, RtLifecycleFailureCode.NONE,
                    "transaction admitted", true);
        }
        static HandoffResult completed(long revision) {
            return new HandoffResult(State.READY, revision, RtLifecycleFailureCode.NONE,
                    "transactions complete", true);
        }
        static HandoffResult blocked(RtLifecycleFailureCode code, String detail) {
            return new HandoffResult(State.BLOCKED, -1L, code, detail, false);
        }
    }
}
