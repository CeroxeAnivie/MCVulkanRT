package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Concurrency and low-coupling checks for bridge producer and replay ports. */
public final class RendererBridgeRoutingSelfTest {
    private static final String BASELINE_SHA = RendererBridgeBaseline.TARGET_JAR_SHA256;

    private RendererBridgeRoutingSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        routesEveryDomainStageWithoutConcreteRendererDependencies();
        rejectsMissingAndFailedHandlersAtTheExactEvent();
        publishesThroughNarrowSinkPort();
        rejectsInvalidProducerDataWithoutPoisoningSequence();
        serializesConcurrentProducersWithoutLostAcceptedEvents();
        System.out.println("RendererBridgeRoutingSelfTest passed");
    }

    private static void routesEveryDomainStageWithoutConcreteRendererDependencies() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeTimeline timeline = oneEventPerRequiredRoute(manifest);
        RendererBridgeReplayRouter router = new RendererBridgeReplayRouter(manifest);
        AtomicInteger routed = new AtomicInteger();
        for (RendererBridgeManifest.Capability capability : manifest.capabilities()) {
            for (RendererBridgeManifest.Stage stage : capability.requiredStages()) {
                router.register(capability.domain(), stage, ignored -> routed.incrementAndGet());
            }
        }
        RendererBridgeReplayRouter.ReplayResult result = router.replay(timeline);
        require(result.accepted() && result.acceptedEvents() == timeline.events().size(),
                "full route table must replay every bridge event: " + result);
        require(routed.get() == timeline.events().size(),
                "bridge router must dispatch every event exactly once");
        require(router.routeCountsByDomain().size() == RendererBridgeManifest.Domain.values().length,
                "route table must expose every bridge domain without renderer back-references");
    }

    private static void rejectsMissingAndFailedHandlersAtTheExactEvent() {
        RendererBridgeManifest manifest = RendererBridgeManifest.full();
        RendererBridgeTimeline timeline = oneEventPerRequiredRoute(manifest);
        RendererBridgeReplayRouter missingRoute = new RendererBridgeReplayRouter(manifest);
        RendererBridgeReplayRouter.ReplayResult missing = missingRoute.replay(timeline);
        require(!missing.accepted() && "missingRoute".equals(missing.reason())
                        && missing.failedSequence() == timeline.events().getFirst().sequence(),
                "missing route must fail at the first unhandled event");

        RendererBridgeTimeline.Event first = timeline.events().getFirst();
        RendererBridgeReplayRouter failedHandler = new RendererBridgeReplayRouter(manifest);
        failedHandler.register(first.domain(), first.stage(), ignored -> {
            throw new IOExceptionMarker();
        });
        RendererBridgeReplayRouter.ReplayResult failed = failedHandler.replay(
                new RendererBridgeTimeline(
                        timeline.formatVersion(), timeline.sessionId(), timeline.baselineSha256(),
                        0L, List.of(first)));
        require(!failed.accepted() && "handlerFailed:IOExceptionMarker".equals(failed.reason())
                        && failed.failedSequence() == first.sequence(),
                "handler exception must remain attached to the exact failed event");
    }

    private static void publishesThroughNarrowSinkPort() {
        RendererBridgeManifest.Capability capability = RendererBridgeManifest.full().capabilities().getFirst();
        RendererBridgeObservation observation = observation(capability, 0L);
        RendererBridgeRecorder recorder = new RendererBridgeRecorder("sink", BASELINE_SHA);
        RendererBridgeSink sink = recorder;
        require(sink.publish(observation) && recorder.snapshot().events().size() == 1,
                "narrow sink must publish without exposing recorder internals");
        require(!RendererBridgeSink.disabled().publish(observation),
                "disabled sink must remain side-effect free");
    }

    private static void rejectsInvalidProducerDataWithoutPoisoningSequence() {
        RendererBridgeManifest.Capability capability =
                RendererBridgeManifest.full().capabilities().getFirst();
        RendererBridgeRecorder recorder = new RendererBridgeRecorder("transactional", BASELINE_SHA);
        try {
            recorder.record(
                    0L, 0L, 0L,
                    capability.domain(), capability.scenarioIds().getFirst(),
                    RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                    " ", Map.of(), List.of());
            throw new AssertionError("invalid producer data must fail validation");
        } catch (IllegalArgumentException expected) {
            require(recorder.attemptedEvents() == 0L,
                    "rejected producer data must not consume a timeline identity");
        }
        require(recorder.publish(observation(capability, 0L)),
                "valid producer data must remain publishable after rejection");
        require(recorder.snapshot().events().getFirst().sequence() == 1L,
                "first accepted event must retain the first sequence identity");
    }

    private static void serializesConcurrentProducersWithoutLostAcceptedEvents() throws Exception {
        final int workers = 8;
        final int eventsPerWorker = 256;
        final int totalEvents = workers * eventsPerWorker;
        RendererBridgeManifest.Capability capability = RendererBridgeManifest.full().capabilities().getFirst();
        RendererBridgeRecorder recorder = new RendererBridgeRecorder(
                RendererBridgeManifest.full(), "concurrent", BASELINE_SHA, totalEvents);
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(workers);
        try {
            for (int worker = 0; worker < workers; worker++) {
                int workerIndex = worker;
                futures.add(executor.submit(() -> {
                    start.await();
                    for (int event = 0; event < eventsPerWorker; event++) {
                        long frame = (long) workerIndex * eventsPerWorker + event;
                        if (!recorder.publish(observation(capability, frame))) {
                            throw new AssertionError("bounded concurrent recorder unexpectedly dropped an event");
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
            require(executor.awaitTermination(10L, TimeUnit.SECONDS),
                    "bridge concurrency test workers did not terminate");
        }
        RendererBridgeTimeline timeline = recorder.snapshot();
        require(timeline.events().size() == totalEvents
                        && recorder.attemptedEvents() == totalEvents
                        && recorder.droppedEvents() == 0L,
                "concurrent producers must preserve every accepted event exactly once");
    }

    private static RendererBridgeObservation observation(
            RendererBridgeManifest.Capability capability,
            long frame
    ) {
        return new RendererBridgeObservation(
                frame,
                frame,
                frame,
                capability.domain(),
                capability.scenarioIds().getFirst(),
                RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                "owner:" + frame,
                Map.of("producer", "test"),
                List.of()
        );
    }

    private static RendererBridgeTimeline oneEventPerRequiredRoute(RendererBridgeManifest manifest) {
        RendererBridgeRecorder recorder = new RendererBridgeRecorder("routes", BASELINE_SHA);
        long frame = 0L;
        for (RendererBridgeManifest.Capability capability : manifest.capabilities()) {
            for (RendererBridgeManifest.Stage stage : capability.requiredStages()) {
                require(recorder.record(
                                frame, frame, frame, capability.domain(), capability.scenarioIds().getFirst(),
                                stage, "owner", Map.of(), List.of()),
                        "route fixture unexpectedly exceeded recorder capacity");
                frame++;
            }
        }
        return recorder.snapshot();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class IOExceptionMarker extends Exception {
        private static final long serialVersionUID = 1L;
    }
}
