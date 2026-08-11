package top.ceroxe.mcvulkanrt.integration.api;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** Host gate for the G5 API-to-Provider ownership and backpressure contract. */
public final class RtRendererApiProviderHandoffSelfTest {
    private RtRendererApiProviderHandoffSelfTest() {
    }

    public static void main(String[] args) {
        notReadyAdmissionRetainsExactTransaction();
        inFlightCompletionBlocksDeltaAdvance();
        providerBackpressureRetriesSameTransaction();
        completionMismatchFailsClosed();
        nestedProviderFailureKeepsActionableCause();
        System.out.println("G5_PROVIDER_HANDOFF_PASS");
    }

    private static void notReadyAdmissionRetainsExactTransaction() {
        ControlledGateway gateway = new ControlledGateway();
        gateway.rejectNext(RtLifecycleFailureCode.NOT_READY);
        RtRendererApiProviderHandoff handoff = new RtRendererApiProviderHandoff(gateway);
        SceneTransaction transaction = SceneTransaction.empty(7L);

        check(handoff.submit(success(transaction)).state()
                        == RtRendererApiProviderHandoff.State.WAITING_PROVIDER,
                "NOT_READY was not classified as retryable");
        check(gateway.calls == 1, "unexpected admission call count after NOT_READY");
        check(handoff.pump().state() == RtRendererApiProviderHandoff.State.IN_FLIGHT,
                "retained transaction was not retried after readiness");
        check(gateway.lastTransaction == transaction, "retry did not retain exact transaction identity");
        gateway.lastTicket.completeSuccess(7L);
        check(handoff.pump().state() == RtRendererApiProviderHandoff.State.READY,
                "successful retry did not reach READY");
    }

    private static void inFlightCompletionBlocksDeltaAdvance() {
        ControlledGateway gateway = new ControlledGateway();
        RtRendererApiProviderHandoff handoff = new RtRendererApiProviderHandoff(gateway);
        SceneTransaction first = SceneTransaction.empty(1L);
        SceneTransaction second = SceneTransaction.empty(2L);

        check(handoff.submit(success(first)).state() == RtRendererApiProviderHandoff.State.IN_FLIGHT,
                "first transaction was not admitted");
        check(handoff.submit(success(second)).state() == RtRendererApiProviderHandoff.State.WAITING_PROVIDER,
                "translator was allowed to advance while apply was in flight");
        check(gateway.calls == 1, "second transaction bypassed in-flight barrier");
        gateway.lastTicket.completeSuccess(1L);
        check(handoff.pump().state() == RtRendererApiProviderHandoff.State.READY,
                "first completion was not observed");
    }

    private static void providerBackpressureRetriesSameTransaction() {
        ControlledGateway gateway = new ControlledGateway();
        RtRendererApiProviderHandoff handoff = new RtRendererApiProviderHandoff(gateway);
        SceneTransaction transaction = SceneTransaction.empty(11L);

        check(handoff.submit(success(transaction)).state() == RtRendererApiProviderHandoff.State.IN_FLIGHT,
                "backpressure transaction was not admitted");
        gateway.lastTicket.completeFailure(
                RtLifecycleFailureCode.PROVIDER_BACKPRESSURE,
                new IllegalStateException("capacity"));
        check(handoff.pump().state() == RtRendererApiProviderHandoff.State.WAITING_PROVIDER,
                "provider backpressure was not retained");
        check(handoff.pump().state() == RtRendererApiProviderHandoff.State.IN_FLIGHT,
                "backpressure transaction was not retried");
        check(gateway.calls == 2, "backpressure retry count mismatch");
        check(gateway.lastTransaction == transaction, "backpressure retry changed transaction identity");
    }

    private static void completionMismatchFailsClosed() {
        ControlledGateway gateway = new ControlledGateway();
        RtRendererApiProviderHandoff handoff = new RtRendererApiProviderHandoff(gateway);
        SceneTransaction transaction = SceneTransaction.empty(19L);
        handoff.submit(success(transaction));
        gateway.lastTicket.completeSuccess(18L);
        RtRendererApiProviderHandoff.HandoffResult result = handoff.pump();
        check(result.state() == RtRendererApiProviderHandoff.State.BLOCKED,
                "revision mismatch did not fail closed");
        check(result.failureCode() == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                "revision mismatch used the wrong failure code");
        check(handoff.snapshot().admittedTransactions() == 1L
                        && handoff.snapshot().completedTransactions() == 0L,
                "failed completion altered success counters");
    }

    private static void nestedProviderFailureKeepsActionableCause() {
        ControlledGateway gateway = new ControlledGateway();
        RtRendererApiProviderHandoff handoff = new RtRendererApiProviderHandoff(gateway);
        handoff.submit(success(SceneTransaction.empty(23L)));
        gateway.lastTicket.completeFailure(
                RtLifecycleFailureCode.SCENE_VALIDATION_REJECTED,
                new IllegalStateException("renderer command failed",
                        new IllegalArgumentException("mesh 9 references missing material 7"))
        );
        RtRendererApiProviderHandoff.HandoffResult result = handoff.pump();
        check(result.state() == RtRendererApiProviderHandoff.State.BLOCKED
                        && result.detail().contains("mesh 9 references missing material 7"),
                "provider failure hid its actionable cause: " + result);
    }

    private static RtApiSceneTranslation success(SceneTransaction transaction) {
        return new RtApiSceneTranslation(transaction, RtApiSceneFailureCode.NONE,
                "test", 0, 0, 0, 0, 0L);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class ControlledGateway implements RtSceneApplyGateway {
        private int calls;
        private RtLifecycleFailureCode nextRejection;
        private ControlledTicket lastTicket;
        private SceneTransaction lastTransaction;

        @Override
        public ApplyTicket apply(SceneTransaction transaction) {
            calls++;
            lastTransaction = transaction;
            if (nextRejection != null) {
                RtLifecycleFailureCode rejection = nextRejection;
                nextRejection = null;
                return ApplyTicket.rejected(rejection);
            }
            lastTicket = new ControlledTicket();
            return lastTicket;
        }

        @Override
        public top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot lifecycleSnapshot() {
            return null;
        }

        private void rejectNext(RtLifecycleFailureCode rejection) {
            nextRejection = rejection;
        }
    }

    private static final class ControlledTicket implements RtSceneApplyGateway.ApplyTicket {
        private boolean done;
        private RayTracingRenderer.SceneUpdateResult result;
        private Throwable failure;
        private RtLifecycleFailureCode failureCode = RtLifecycleFailureCode.NONE;

        @Override public boolean accepted() { return true; }
        @Override public RtLifecycleFailureCode rejection() { return RtLifecycleFailureCode.NONE; }
        @Override public boolean isDone() { return done; }
        @Override public RayTracingRenderer.SceneUpdateResult resultNow() { return result; }
        @Override public Throwable failureNow() { return failure; }
        @Override public RtLifecycleFailureCode completionFailureCode() { return failureCode; }

        private void completeSuccess(long revision) {
            done = true;
            result = new RayTracingRenderer.SceneUpdateResult(revision);
        }

        private void completeFailure(RtLifecycleFailureCode code, Throwable failure) {
            done = true;
            this.failureCode = code;
            this.failure = failure;
        }
    }
}
