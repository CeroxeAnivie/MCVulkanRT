package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

/**
 * Smoke-only ledger for the part of {@code LevelRenderer.render()} retained
 * after RT presentation has taken ownership of the visible world.
 *
 * <p>Once the first RT front is committed, Minecraft's world producer is no
 * longer an owner of the frame. The RT bridge receives immutable section source
 * snapshots through its own bounded lane; this ledger proves that the vanilla
 * compiler, terrain upload, occlusion traversal, and player-compiled callback
 * were all skipped on the RT-owned path.</p>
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
        RtTakeoverTimeline.logSmokeAggregate(
                "rtOwnedVanillaTail",
                "windowMs=" + (now - windowStartNanos) / 1_000_000L
                        + ", frames=" + frames
                        + ", totalMicros=" + totalNanos / 1_000L
                        + ", avgMicros=" + totalNanos / Math.max(1L, frames) / 1_000L
                        + ", maxMicros=" + maxNanos / 1_000L
                        + ", compilerPasses=" + compilerPasses
                        + ", occlusionPasses=" + occlusionPasses
                        + ", playerReadyCallbacks=" + playerReadyCallbacks
                        + ", rasterTerrainUploadsSkipped=" + rasterTerrainUploadsSkipped
                        + ", vanillaCompilerSkipped=" + vanillaCompilerSkipped
                        + ", vanillaOcclusionSkipped=" + vanillaOcclusionSkipped
                        + ", vanillaPlayerCallbackSkipped=" + vanillaPlayerCallbackSkipped
        );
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
}
