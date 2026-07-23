package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.BiConsumer;

/**
 * Owns the complete non-generating Minecraft resident-window observation transaction.
 *
 * <p>The transaction probes only newly entered columns, records loaded geometry truth, queues
 * foreground source work, then publishes retirement before exposing the next source target. This
 * order prevents a moving 32-chunk window from retaining departed columns or admitting new source
 * against an unpublished old membership.</p>
 */
final class MinecraftResidentWindowOwner<T> {
    private final MinecraftResidentWindowState windowState;
    private final MinecraftTerrainResidencyOwner terrainResidency;
    private final MinecraftChunkAdmissionOwner<T> chunkAdmission;
    private final BiFunction<ChunkKey, T, Set<SectionKey>> geometrySections;
    private final BiConsumer<ChunkKey, Throwable> lookupFailureObserver;

    MinecraftResidentWindowOwner(
            MinecraftResidentWindowState windowState,
            MinecraftTerrainResidencyOwner terrainResidency,
            MinecraftChunkAdmissionOwner<T> chunkAdmission,
            BiFunction<ChunkKey, T, Set<SectionKey>> geometrySections,
            BiConsumer<ChunkKey, Throwable> lookupFailureObserver
    ) {
        this.windowState = Objects.requireNonNull(windowState, "windowState");
        this.terrainResidency = Objects.requireNonNull(terrainResidency, "terrainResidency");
        this.chunkAdmission = Objects.requireNonNull(chunkAdmission, "chunkAdmission");
        this.geometrySections = Objects.requireNonNull(geometrySections, "geometrySections");
        this.lookupFailureObserver = Objects.requireNonNull(lookupFailureObserver, "lookupFailureObserver");
    }

    RefreshResult refresh(
            ChunkKey cameraChunk,
            int requestedRadius,
            Set<ChunkKey> visibleChunkKeys,
            Set<ChunkKey> foregroundColumns,
            Function<ChunkKey, T> nonGeneratingLookup,
            RendererSceneObservationPort renderer
    ) {
        ChunkKey camera = Objects.requireNonNull(cameraChunk, "cameraChunk");
        if (requestedRadius < 1) throw new IllegalArgumentException("requestedRadius must be positive");
        Set<ChunkKey> visible = Set.copyOf(Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys"));
        Set<ChunkKey> foreground = Set.copyOf(Objects.requireNonNull(foregroundColumns, "foregroundColumns"));
        Function<ChunkKey, T> lookup = Objects.requireNonNull(nonGeneratingLookup, "nonGeneratingLookup");
        RendererSceneObservationPort checkedRenderer = Objects.requireNonNull(renderer, "renderer");

        MinecraftResidentWindowState.ClientChunkCacheWindow cacheWindow = windowState.clientCacheWindow();
        int radius = cacheWindow.effectiveResidentRadius(requestedRadius);
        int observedLoadedChunks = 0;
        int newlyQueuedForegroundChunks = 0;
        int lookupFailures = 0;
        Set<ChunkKey> previouslyResident = terrainResidency.snapshot().residentChunks();
        for (ChunkKey key : terrainResidency.nextTruthProbeColumns(camera, radius)) {
            T chunk;
            try {
                chunk = lookup.apply(key);
            } catch (RuntimeException | LinkageError failure) {
                lookupFailures++;
                lookupFailureObserver.accept(key, failure);
                continue;
            }
            if (chunk == null) continue;
            MinecraftTerrainResidencyOwner.LoadedObservation observation = terrainResidency.observeLoadedChunk(
                    key,
                    Set.copyOf(geometrySections.apply(key, chunk))
            );
            if (observation.newlyLoaded()) observedLoadedChunks++;
            /*
             * Client-cache lifetime and RT-resident lifetime are intentionally distinct. A column
             * may remain loaded by Minecraft after it left the renderer window; its bridge source
             * was nevertheless retired. Re-entering the RT window must therefore admit a fresh
             * source even when loaded() correctly reports an already-known client-cache identity.
             */
            if (!previouslyResident.contains(key) && foreground.contains(key)) {
                chunkAdmission.admit(key, chunk, false, TerrainIngressSource.FRUSTUM_DISCOVERY);
                newlyQueuedForegroundChunks++;
            }
        }

        MinecraftTerrainResidencyOwner.Publication publication =
                terrainResidency.refreshWindowAndPublish(camera, radius, checkedRenderer);
        TerrainResidencySnapshot residency = publication.snapshot();
        int residentOnly = windowState.residentOnlyChunkCount(residency, visible);
        MinecraftResidentWindowState.ResidentWindowSnapshot telemetry =
                new MinecraftResidentWindowState.ResidentWindowSnapshot(
                        observedLoadedChunks,
                        visible.size(),
                        residentOnly,
                        residency.enteredChunks().size(),
                        residency.retiredChunks().size(),
                        newlyQueuedForegroundChunks,
                        requestedRadius,
                        cacheWindow.known(),
                        cacheWindow.radius(),
                        cacheWindow.cameraOffsetX(camera),
                        cacheWindow.cameraOffsetZ(camera)
                );
        windowState.publish(telemetry);
        return new RefreshResult(residency, telemetry, publication.changed(), lookupFailures);
    }

    record RefreshResult(
            TerrainResidencySnapshot residency,
            MinecraftResidentWindowState.ResidentWindowSnapshot telemetry,
            boolean membershipChanged,
            int lookupFailures
    ) {
        RefreshResult {
            residency = Objects.requireNonNull(residency, "residency");
            telemetry = Objects.requireNonNull(telemetry, "telemetry");
            if (lookupFailures < 0) throw new IllegalArgumentException("lookupFailures must not be negative");
        }
    }
}
