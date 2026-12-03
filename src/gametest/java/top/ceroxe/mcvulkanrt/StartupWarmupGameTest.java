package top.ceroxe.mcvulkanrt;

import jdk.jfr.Event;
import jdk.jfr.Name;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

public final class StartupWarmupGameTest {
    public static final boolean ENABLED = System.getProperty("mcvulkanrt.startupRoute") != null;
    // Driver-side PSO creation can cross two minutes on a cold disk cache.
    private static final int STARTUP_TIMEOUT_TICKS = 4800;

    private StartupWarmupGameTest() {}

    @Name("mcvulkanrt.StartupLoop")
    public static final class StartupLoop extends Event {
        public boolean world;
        public String screen;
        public String rtStage;
    }

    @Name("mcvulkanrt.StartupShutdown")
    static final class StartupShutdown extends Event {
        String route;
        boolean completed;
    }

    static void run(ClientGameTestContext context, String route) {
        boolean waitForMenu = switch (route) {
            case "menu-wait" -> true;
            case "immediate-world" -> false;
            default -> throw new IllegalArgumentException("Unknown startup route: " + route);
        };
        if (waitForMenu) awaitRendererReady(context);
        try (var world = new StartupWorld(context, route)) {
            context.runOnClient(client -> {
                boolean ready = TerrainBridge.startupReady();
                MCVulkanRTClient.LOG.info("RTXPT_STARTUP_ROUTE: route={}, readyBeforeOpen={}", route, ready);
                if (ready != waitForMenu) throw new AssertionError("Unexpected startup timing for " + route);
                client.createWorldOpenFlows().openWorld("water-sweep",
                        () -> { throw new AssertionError("Startup fixture opening was cancelled"); });
            });
            context.waitFor(client -> {
                var mode = RenderStatus.current().mode();
                if (mode == RenderStatus.Mode.FALLBACK) throw new AssertionError("RTXPT startup fell back");
                return client.level != null && mode == RenderStatus.Mode.ACTIVE;
            }, STARTUP_TIMEOUT_TICKS);
            MCVulkanRTClient.LOG.info("RTXPT_STARTUP_ROUTE: route={}, takeover=true", route);
        }
    }

    static void awaitRendererReady(ClientGameTestContext context) {
        context.waitFor(client -> {
            var status = RenderStatus.current();
            if (status.mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(status);
            return TerrainBridge.startupReady();
        }, STARTUP_TIMEOUT_TICKS);
    }

    private record StartupWorld(ClientGameTestContext context, String route) implements AutoCloseable {
        @Override public void close() {
            var shutdown = new StartupShutdown();
            shutdown.route = route;
            shutdown.begin();
            try {
                AcceptanceBenchmark.disconnectAcceptanceWorld(context);
                if (ThreadingImpl.isServerRunning)
                    throw new IllegalStateException("Startup fixture server did not exit: " + route);
                shutdown.completed = true;
                MCVulkanRTClient.LOG.info("RTXPT_STARTUP_ROUTE: route={}, serverStopped=true", route);
            } finally {
                shutdown.commit();
            }
        }
    }
}
