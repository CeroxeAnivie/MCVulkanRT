package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Exact-route replay port for headless, runtime, native and pixel consumers.
 *
 * <p>Routes are keyed by domain and stage rather than concrete renderer class.
 * Missing routes and handler failures reject replay at the first event without
 * mutating bridge policy or falling back to another rendering path.</p>
 */
public final class RendererBridgeReplayRouter {
    private final RendererBridgeManifest manifest;
    private final Map<Route, Handler> routes = new HashMap<>();

    public RendererBridgeReplayRouter(RendererBridgeManifest manifest) {
        this.manifest = Objects.requireNonNull(manifest, "manifest");
    }

    public synchronized void register(
            RendererBridgeManifest.Domain domain,
            RendererBridgeManifest.Stage stage,
            Handler handler
    ) {
        Route route = new Route(
                Objects.requireNonNull(domain, "domain"),
                Objects.requireNonNull(stage, "stage"));
        if (routes.putIfAbsent(route, Objects.requireNonNull(handler, "handler")) != null) {
            throw new IllegalStateException("renderer bridge route is already registered: " + route);
        }
    }

    public synchronized Map<RendererBridgeManifest.Domain, Integer> routeCountsByDomain() {
        EnumMap<RendererBridgeManifest.Domain, Integer> counts =
                new EnumMap<>(RendererBridgeManifest.Domain.class);
        for (Route route : routes.keySet()) {
            counts.merge(route.domain(), 1, Integer::sum);
        }
        return Map.copyOf(counts);
    }

    public ReplayResult replay(RendererBridgeTimeline timeline) {
        Objects.requireNonNull(timeline, "timeline");
        if (!timeline.captureComplete()) {
            return ReplayResult.rejected(0, -1L, "captureIncomplete");
        }
        int accepted = 0;
        for (RendererBridgeTimeline.Event event : timeline.events()) {
            RendererBridgeManifest.Capability capability;
            try {
                capability = manifest.capability(event.domain());
            } catch (IllegalArgumentException missing) {
                return ReplayResult.rejected(accepted, event.sequence(), "unknownDomain");
            }
            if (!capability.ownsScenario(event.scenarioId())) {
                return ReplayResult.rejected(accepted, event.sequence(), "unknownScenario");
            }
            Handler handler;
            synchronized (this) {
                handler = routes.get(new Route(event.domain(), event.stage()));
            }
            if (handler == null) {
                return ReplayResult.rejected(accepted, event.sequence(), "missingRoute");
            }
            try {
                handler.accept(event);
            } catch (Exception failure) {
                return ReplayResult.rejected(
                        accepted,
                        event.sequence(),
                        "handlerFailed:" + failure.getClass().getSimpleName()
                );
            }
            accepted++;
        }
        return ReplayResult.accepted(accepted);
    }

    @FunctionalInterface
    public interface Handler {
        void accept(RendererBridgeTimeline.Event event) throws Exception;
    }

    public record ReplayResult(
            boolean accepted,
            int acceptedEvents,
            long failedSequence,
            String reason
    ) {
        public ReplayResult {
            if (acceptedEvents < 0 || failedSequence < -1L) {
                throw new IllegalArgumentException("replay result identities are outside their domains");
            }
            reason = RendererBridgeManifest.requireText(reason, "reason");
            if (accepted && failedSequence != -1L) {
                throw new IllegalArgumentException("accepted replay cannot identify a failed event");
            }
        }

        private static ReplayResult accepted(int events) {
            return new ReplayResult(true, events, -1L, "accepted");
        }

        private static ReplayResult rejected(int events, long sequence, String reason) {
            return new ReplayResult(false, events, sequence, reason);
        }
    }

    private record Route(RendererBridgeManifest.Domain domain, RendererBridgeManifest.Stage stage) {
    }
}
