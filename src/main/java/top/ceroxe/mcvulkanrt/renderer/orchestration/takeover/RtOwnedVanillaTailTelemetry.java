package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * Smoke-only ledger for the part of {@code LevelRenderer.render()} retained
 * after RT presentation has taken ownership of the visible world.
 *
 * <p>Once the first RT front is committed, Minecraft's world producer is no
 * longer an owner of the frame. The RT bridge receives immutable section source
 * snapshots through its own bounded lane. The RT-owned policy intentionally
 * preserves Minecraft's section compiler and occlusion update because they
 * advance immutable source and streaming state; it skips raster terrain upload
 * and the player-ready callback. This ledger records the policy actually
 * executed instead of inferring it from takeover. It emits a bounded primitive
 * JFR window rather than formatting a normal log line on the render thread.</p>
 */
public final class RtOwnedVanillaTailTelemetry {
    private static long windowStartNanos;
    private static long frames;
    private static long totalNanos;
    private static long maxNanos;
    private static long compilerPasses;
    private static long occlusionPasses;
    private static long playerReadyCallbacks;
    private static long rasterTerrainUploadsSkipped;
    private static long vanillaCompilerSkipped;
    private static long vanillaOcclusionSkipped;
    private static long vanillaPlayerCallbackSkipped;

    private RtOwnedVanillaTailTelemetry() {
    }

    public static void record(
            long elapsedNanos,
            boolean compilerRan,
            boolean occlusionRan,
            boolean playerReadyCallbackRan
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (windowStartNanos == 0L) {
            windowStartNanos = now;
        }
        frames++;
        totalNanos += Math.max(0L, elapsedNanos);
        maxNanos = Math.max(maxNanos, Math.max(0L, elapsedNanos));
        if (compilerRan) {
            compilerPasses++;
        }
        if (occlusionRan) {
            occlusionPasses++;
        }
        if (playerReadyCallbackRan) {
            playerReadyCallbacks++;
        }
        /* This branch is entered only after a committed RT presentation. */
        rasterTerrainUploadsSkipped++;
        if (!compilerRan) {
            vanillaCompilerSkipped++;
        }
        if (!occlusionRan) {
            vanillaOcclusionSkipped++;
        }
        if (!playerReadyCallbackRan) {
            vanillaPlayerCallbackSkipped++;
        }

        if (now - windowStartNanos < 1_000_000_000L) {
            return;
        }
        emitWindow(now - windowStartNanos);
        windowStartNanos = now;
        frames = 0L;
        totalNanos = 0L;
        maxNanos = 0L;
        compilerPasses = 0L;
        occlusionPasses = 0L;
        playerReadyCallbacks = 0L;
        rasterTerrainUploadsSkipped = 0L;
        vanillaCompilerSkipped = 0L;
        vanillaOcclusionSkipped = 0L;
        vanillaPlayerCallbackSkipped = 0L;
    }

    private static void emitWindow(long windowNanos) {
        RtOwnedVanillaTailEvent event = new RtOwnedVanillaTailEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.windowNanos = Math.max(0L, windowNanos);
        event.frames = frames;
        event.totalNanos = totalNanos;
        event.maxNanos = maxNanos;
        event.compilerPasses = compilerPasses;
        event.occlusionPasses = occlusionPasses;
        event.playerReadyCallbacks = playerReadyCallbacks;
        event.rasterTerrainUploadsSkipped = rasterTerrainUploadsSkipped;
        event.vanillaCompilerSkipped = vanillaCompilerSkipped;
        event.vanillaOcclusionSkipped = vanillaOcclusionSkipped;
        event.vanillaPlayerCallbackSkipped = vanillaPlayerCallbackSkipped;
        event.commit();
    }

    @Name("top.ceroxe.mcvulkanrt.RtOwnedVanillaTail")
    @Label("MCVulkanRT RT-Owned Vanilla Tail")
    @Category({"MCVulkanRT", "Renderer", "Takeover"})
    @StackTrace(false)
    static final class RtOwnedVanillaTailEvent extends Event {
        long windowNanos;
        long frames;
        long totalNanos;
        long maxNanos;
        long compilerPasses;
        long occlusionPasses;
        long playerReadyCallbacks;
        long rasterTerrainUploadsSkipped;
        long vanillaCompilerSkipped;
        long vanillaOcclusionSkipped;
        long vanillaPlayerCallbackSkipped;
    }
}
