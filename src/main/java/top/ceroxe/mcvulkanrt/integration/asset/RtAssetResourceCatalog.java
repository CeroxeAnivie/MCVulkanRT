package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Two-phase reload publication; old generations remain valid through snapshot references. */
public final class RtAssetResourceCatalog {
    private static final AtomicLong NEXT_GENERATION = new AtomicLong();
    private static final AtomicLong NEXT_RELOAD_TOKEN = new AtomicLong();
    private static final AtomicReference<RtAssetResourceGeneration> CURRENT =
            new AtomicReference<>(RtAssetResourceGeneration.unavailable());
    private static final AtomicReference<RtAssetAnimationClock> ANIMATION_CLOCK =
            new AtomicReference<>(new RtAssetAnimationClock(RtAssetResourceGeneration.unavailable()));
    private static final AtomicReference<RtExternalTextureResourceGeneration> EXTERNAL_TEXTURES =
            new AtomicReference<>(RtExternalTextureResourceGeneration.unavailable());
    private static final Object RELOAD_LOCK = new Object();

    private static volatile PendingReload pendingReload;
    private static long reloadsStarted;
    private static long reloadsPrepared;
    private static long reloadsSealed;
    private static long reloadsActivated;
    private static long reloadsAborted;
    private static long reloadFailures;

    private RtAssetResourceCatalog() {
    }

    public static RtAssetResourceGeneration current() {
        return CURRENT.getAcquire();
    }

    /** Starts one global Minecraft resource reload before any listener prepares new state. */
    public static long beginReload() {
        long token;
        boolean overlap;
        synchronized (RELOAD_LOCK) {
            overlap = pendingReload != null;
            if (overlap) {
                reloadFailures = incrementMetric(reloadFailures);
                token = 0L;
            } else {
                token = increment(NEXT_RELOAD_TOKEN, "resource reload token");
                pendingReload = new PendingReload(token, null, null, false);
                reloadsStarted = incrementMetric(reloadsStarted);
            }
        }
        RtAssetResourceReloadReporter.reportAfterChange(snapshot());
        if (overlap) {
            throw new IllegalStateException("resource reload overlapped an unfinished generation");
        }
        return token;
    }

    /** Freezes ModelManager state but deliberately does not expose it to snapshot consumers. */
    public static void prepare(
            ModelManager modelManager,
            ResourceManager resources,
            long reloadToken
    ) {
        long generation = increment(NEXT_GENERATION, "resource generation");
        RtAssetResourceGeneration candidate = RtAssetResourceCatalogBuilder.build(
                modelManager, resources, generation
        );
        stagePrepared(reloadToken, candidate, new RtExternalTextureResourceGeneration(
                generation, Objects.requireNonNull(resources, "resources")
        ));
    }

    /** Marks the whole Minecraft reload successful and returns the token to enqueue at G2. */
    public static ReloadCommit sealReload() {
        ReloadCommit commit;
        boolean invalid;
        synchronized (RELOAD_LOCK) {
            PendingReload pending = pendingReload;
            if (pending == null) return null;
            invalid = pending.candidate == null || pending.sealed;
            if (invalid) {
                reloadFailures = incrementMetric(reloadFailures);
                commit = null;
            } else {
                pendingReload = new PendingReload(
                        pending.token, pending.candidate, pending.externalTextures, true
                );
                reloadsSealed = incrementMetric(reloadsSealed);
                commit = new ReloadCommit(pending.token, pending.candidate.generation());
            }
        }
        RtAssetResourceReloadReporter.reportAfterChange(snapshot());
        if (invalid) {
            throw new IllegalStateException("resource reload completed without one prepared candidate");
        }
        return commit;
    }

    /** Called only by the client-thread G2 consumer after the matching success event is accepted. */
    public static boolean activatePrepared(long reloadToken, long resourceGeneration) {
        boolean activated;
        synchronized (RELOAD_LOCK) {
            PendingReload pending = pendingReload;
            if (pending == null || !pending.sealed || pending.token != reloadToken
                    || pending.candidate.generation() != resourceGeneration) {
                reloadFailures = incrementMetric(reloadFailures);
                activated = false;
            } else {
                CURRENT.setRelease(pending.candidate);
                EXTERNAL_TEXTURES.setRelease(pending.externalTextures);
                ANIMATION_CLOCK.setRelease(new RtAssetAnimationClock(pending.candidate));
                pendingReload = null;
                reloadsActivated = incrementMetric(reloadsActivated);
                activated = true;
            }
        }
        RtAssetResourceReloadReporter.reportAfterChange(snapshot());
        return activated;
    }

    /** Failure rollback is exact and never changes the active generation. */
    public static void abortReload() {
        boolean aborted;
        synchronized (RELOAD_LOCK) {
            aborted = pendingReload != null;
            if (aborted) {
                pendingReload = null;
                reloadsAborted = incrementMetric(reloadsAborted);
            }
        }
        if (aborted) RtAssetResourceReloadReporter.reportAfterChange(snapshot());
    }

    public static boolean reloadPending() {
        return pendingReload != null;
    }

    /** Called once after vanilla advances every atlas animation state for the same game tick. */
    public static void tickAnimations() {
        ANIMATION_CLOCK.getAcquire().tick();
    }

    /** Drains only latest phases; backpressure leaves the exact dirty bit owned by the clock. */
    public static int drainAnimationUpdates(RtAnimationTextureSink sink, int maximum) {
        return ANIMATION_CLOCK.getAcquire().drainTo(sink, maximum);
    }

    public static RtAssetResourceCatalogSnapshot snapshot() {
        synchronized (RELOAD_LOCK) {
            PendingReload pending = pendingReload;
            return new RtAssetResourceCatalogSnapshot(
                    CURRENT.getAcquire().generation(),
                    pending == null ? 0L : pending.token,
                    pending == null || pending.candidate == null
                            ? 0L : pending.candidate.generation(),
                    reloadsStarted, reloadsPrepared, reloadsSealed, reloadsActivated,
                    reloadsAborted, reloadFailures,
                    pending != null, pending != null && pending.candidate != null,
                    pending != null && pending.sealed
            );
        }
    }

    public static RtExternalTextureResourceGeneration externalTextures() {
        return EXTERNAL_TEXTURES.getAcquire();
    }

    static void stagePrepared(
            long reloadToken,
            RtAssetResourceGeneration candidate,
            RtExternalTextureResourceGeneration externalTextures
    ) {
        if (candidate == null || !candidate.available()) {
            throw new IllegalArgumentException("prepared resource generation must be available");
        }
        if (externalTextures == null
                || externalTextures.generation() != candidate.generation()) {
            throw new IllegalArgumentException("external texture generation must align");
        }
        boolean invalid;
        synchronized (RELOAD_LOCK) {
            PendingReload pending = pendingReload;
            invalid = pending == null || pending.token != reloadToken || pending.candidate != null
                    || pending.sealed;
            if (invalid) {
                reloadFailures = incrementMetric(reloadFailures);
            } else {
                pendingReload = new PendingReload(
                        reloadToken, candidate, externalTextures, false
                );
                reloadsPrepared = incrementMetric(reloadsPrepared);
            }
        }
        RtAssetResourceReloadReporter.reportAfterChange(snapshot());
        if (invalid) {
            throw new IllegalStateException("prepared resource generation has no matching reload owner");
        }
    }

    /** Test-only detached generation seam; production always supplies the reload ResourceManager. */
    static void stagePrepared(long reloadToken, RtAssetResourceGeneration candidate) {
        stagePrepared(
                reloadToken, candidate,
                RtExternalTextureResourceGeneration.detached(candidate.generation())
        );
    }

    private static long increment(AtomicLong counter, String name) {
        return counter.updateAndGet(previous -> {
            if (previous == Long.MAX_VALUE) throw new IllegalStateException(name + " exhausted");
            return previous + 1L;
        });
    }

    private static long incrementMetric(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    public record ReloadCommit(long reloadToken, long resourceGeneration) {
        public ReloadCommit {
            if (reloadToken <= 0L || resourceGeneration <= 0L) {
                throw new IllegalArgumentException("reload commit identities must be positive");
            }
        }
    }

    private record PendingReload(
            long token,
            RtAssetResourceGeneration candidate,
            RtExternalTextureResourceGeneration externalTextures,
            boolean sealed
    ) {
    }
}
