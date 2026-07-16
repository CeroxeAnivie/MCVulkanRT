package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Frame-lifetime collector for non-terrain render facts.
 *
 * <p>Minecraft 26.2 extracts entities, dropped-item clusters, block entities,
 * particles, sky, and beams through renderer paths that are separate from
 * terrain sections. This collector is the renderer-owned boundary for those
 * facts: future mixins should convert Minecraft state into the immutable value
 * records from {@link DynamicRenderScene}, then submit those records here. The
 * collector deliberately owns revisioning, de-duplication, clear semantics, and
 * GPU-capacity clipping so individual hook sites cannot silently invent
 * incompatible lifetime rules.</p>
 */
public final class DynamicRenderSceneCollector {
    private final Limits limits;
    private final LinkedHashMap<Long, DynamicRenderScene.DynamicPrimitive> primitives = new LinkedHashMap<>();
    /* Model instances use persistent RT slot identities, not the bounded analytic primitive lane. */
    private final LinkedHashMap<Long, DynamicRenderScene.DynamicModelInstance> modelInstances = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DynamicRenderScene.BillboardParticle> particles = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DynamicRenderScene.Beam> beams = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DynamicRenderScene.BlockDecal> blockDecals = new LinkedHashMap<>();
    private final ArrayList<DynamicRenderScene.WeatherColumn> weatherColumns = new ArrayList<>();
    private final EnumMap<DynamicRenderScene.CelestialKind, DynamicRenderScene.CelestialBody> celestialBodies =
            new EnumMap<>(DynamicRenderScene.CelestialKind.class);
    private final LinkedHashMap<Long, DynamicRenderScene.SceneLight> lights = new LinkedHashMap<>();
    private DynamicRenderScene.EnvironmentState environmentState = DynamicRenderScene.EnvironmentState.unknown();
    private long nextRevision = 1L;
    private boolean dirty;
    private boolean clearRequested;
    private boolean frameCollectionActive;
    private boolean lastDrainedHadRenderContent;
    private DynamicRenderScene lastDrainedScene = DynamicRenderScene.empty();
    private Summary lastDrainSummary = Summary.empty();

    public DynamicRenderSceneCollector() {
        this(Limits.gpuDefault());
    }

    public DynamicRenderSceneCollector(Limits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public synchronized void submitPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        DynamicRenderScene.DynamicPrimitive fact = Objects.requireNonNull(primitive, "primitive");
        beginContentUpdate();
        primitives.put(fact.id(), fact);
    }

    public synchronized void submitModelInstance(DynamicRenderScene.DynamicModelInstance instance) {
        DynamicRenderScene.DynamicModelInstance fact = Objects.requireNonNull(instance, "instance");
        beginContentUpdate();
        modelInstances.put(fact.id(), fact);
    }

    public synchronized void submitParticle(DynamicRenderScene.BillboardParticle particle) {
        DynamicRenderScene.BillboardParticle fact = Objects.requireNonNull(particle, "particle");
        beginContentUpdate();
        particles.put(fact.id(), fact);
    }

    public synchronized void submitBeam(DynamicRenderScene.Beam beam) {
        DynamicRenderScene.Beam fact = Objects.requireNonNull(beam, "beam");
        beginContentUpdate();
        beams.put(fact.id(), fact);
    }

    public synchronized void submitBlockDecal(DynamicRenderScene.BlockDecal decal) {
        DynamicRenderScene.BlockDecal fact = Objects.requireNonNull(decal, "decal");
        beginContentUpdate();
        blockDecals.put(fact.stableId(), fact);
    }

    public synchronized void submitWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        DynamicRenderScene.WeatherColumn fact = Objects.requireNonNull(column, "column");
        beginContentUpdate();
        weatherColumns.add(fact);
    }

    public synchronized void submitCelestialBody(DynamicRenderScene.CelestialBody body) {
        DynamicRenderScene.CelestialBody fact = Objects.requireNonNull(body, "body");
        beginContentUpdate();
        celestialBodies.put(fact.kind(), fact);
    }

    public synchronized void submitLight(DynamicRenderScene.SceneLight light) {
        DynamicRenderScene.SceneLight fact = Objects.requireNonNull(light, "light");
        beginContentUpdate();
        lights.put(fact.id(), fact);
    }

    public synchronized void submitEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        DynamicRenderScene.EnvironmentState fact = Objects.requireNonNull(state, "state");
        if (!fact.hasRenderContent()) {
            return;
        }
        beginContentUpdate();
        environmentState = fact;
    }

    public synchronized void beginFrameCollection() {
        /*
         * Minecraft 26.2 extracts and submits non-terrain render state as a
         * per-LevelRenderer frame collection. UE5's FRayTracingInstanceCollector
         * has the same lifetime: a frame owns the temporary dynamic RT instances
         * gathered for that view. Once a hook site opts into this mode, stale
         * facts from an older frame must not survive merely because the new frame
         * contains no entities, particles, beams, or sky facts.
         *
         * LevelExtractor owns the normal begin hook, while LevelRenderer owns the
         * final frame facts and replacement decision. The renderer hook must be a
         * safe fallback when extraction injection is unavailable, so a repeated
         * begin in the same frame is intentionally idempotent instead of clearing
         * entity and particle facts already extracted for that frame.
         */
        if (frameCollectionActive) {
            return;
        }
        primitives.clear();
        modelInstances.clear();
        particles.clear();
        beams.clear();
        blockDecals.clear();
        weatherColumns.clear();
        celestialBodies.clear();
        lights.clear();
        environmentState = DynamicRenderScene.EnvironmentState.unknown();
        clearRequested = false;
        dirty = false;
        frameCollectionActive = true;
    }

    public synchronized void endFrameCollection() {
        if (!frameCollectionActive) {
            return;
        }
        frameCollectionActive = false;
        if (totalPendingElements() > 0) {
            dirty = true;
            return;
        }
        if (lastDrainedHadRenderContent) {
            clearRequested = true;
            dirty = true;
        }
    }

    public synchronized void requestClear() {
        primitives.clear();
        modelInstances.clear();
        particles.clear();
        beams.clear();
        blockDecals.clear();
        weatherColumns.clear();
        celestialBodies.clear();
        lights.clear();
        environmentState = DynamicRenderScene.EnvironmentState.unknown();
        clearRequested = true;
        dirty = true;
    }

    public synchronized boolean requiresImmediateDrain() {
        if (!dirty) {
            return false;
        }
        if (clearRequested) {
            return true;
        }
        if (!modelInstances.isEmpty()) {
            return true;
        }
        for (DynamicRenderScene.DynamicPrimitive primitive : primitives.values()) {
            if (primitive.usesTlasGeometry()) {
                return true;
            }
        }
        return false;
    }

    public synchronized DynamicRenderScene drain(RendererFrameState frameState) {
        if (!dirty) {
            lastDrainSummary = Summary.empty();
            return DynamicRenderScene.empty();
        }

        if (clearRequested || totalPendingElements() == 0) {
            long revision = nextRevision();
            DynamicRenderScene clearScene = new DynamicRenderScene(
                    revision,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    DynamicRenderScene.EnvironmentState.unknown()
            );
            clearRequested = false;
            dirty = false;
            lastDrainedHadRenderContent = false;
            lastDrainedScene = clearScene;
            lastDrainSummary = new Summary(
                    revision,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    true
            );
            return clearScene;
        }

        RendererFrameState effectiveFrameState =
                frameState == null ? RendererFrameState.unavailable() : frameState;
        ArrayList<DynamicRenderScene.DynamicPrimitive> analyticCandidates = new ArrayList<>();
        ArrayList<DynamicRenderScene.DynamicPrimitive> tlasCandidates = new ArrayList<>();
        for (DynamicRenderScene.DynamicPrimitive primitive : primitives.values()) {
            (primitive.usesTlasGeometry() ? tlasCandidates : analyticCandidates).add(primitive);
        }
        List<DynamicRenderScene.DynamicPrimitive> selectedAnalyticPrimitives = selectNearest(
                analyticCandidates,
                limits.maxAnalyticPrimitives(),
                effectiveFrameState,
                DynamicRenderSceneCollector::primitivePriorityPoint
        );
        List<DynamicRenderScene.DynamicPrimitive> selectedTlasPrimitives = selectNearest(
                tlasCandidates,
                limits.maxTlasPrimitives(),
                effectiveFrameState,
                DynamicRenderSceneCollector::primitivePriorityPoint
        );
        HashSet<Long> selectedPrimitiveIds = new HashSet<>(
                selectedAnalyticPrimitives.size() + selectedTlasPrimitives.size()
        );
        for (DynamicRenderScene.DynamicPrimitive primitive : selectedAnalyticPrimitives) {
            selectedPrimitiveIds.add(primitive.id());
        }
        for (DynamicRenderScene.DynamicPrimitive primitive : selectedTlasPrimitives) {
            selectedPrimitiveIds.add(primitive.id());
        }
        ArrayList<DynamicRenderScene.DynamicPrimitive> selectedPrimitives =
                new ArrayList<>(selectedPrimitiveIds.size());
        for (DynamicRenderScene.DynamicPrimitive primitive : primitives.values()) {
            if (selectedPrimitiveIds.contains(primitive.id())) {
                selectedPrimitives.add(primitive);
            }
        }
        /*
         * Vanilla extracts entities in raster-frustum traversal order. That
         * order changes when the camera turns even if the stable RT candidate
         * set, BLAS asset, and transform payload are unchanged. TLAS UPDATE
         * eligibility is positional in Vulkan instance input, so canonicalize
         * the handoff by persistent primitive ID before comparing generations.
         * This is the CPU counterpart of UE GPUScene's stable instance slots:
         * only real membership changes alter topology; view traversal can
         * change transforms/material payload but never instance layout.
         */
        selectedPrimitives.sort(Comparator.comparingLong(DynamicRenderScene.DynamicPrimitive::id));
        /*
         * The legacy MODEL compatibility lane and the persistent model stream
         * share one Vulkan TLAS instance budget.  Reserve legacy selections
         * first so old hook sites retain their established behavior, then admit
         * canonical persistent slots without exceeding the native limit.
         */
        int remainingModelSlots = Math.max(0, limits.maxTlasPrimitives() - selectedTlasPrimitives.size());
        List<DynamicRenderScene.DynamicModelInstance> selectedModelInstances =
                firstValues(modelInstances.values(), remainingModelSlots);
        List<DynamicRenderScene.BillboardParticle> selectedParticles = selectNearest(
                particles.values(),
                limits.maxParticles(),
                effectiveFrameState,
                DynamicRenderSceneCollector::particlePriorityPoint
        );
        List<DynamicRenderScene.Beam> selectedBeams = selectNearest(
                beams.values(),
                limits.maxBeams(),
                effectiveFrameState,
                DynamicRenderSceneCollector::beamPriorityPoint
        );
        ArrayList<DynamicRenderScene.BlockDecal> selectedBlockDecals = new ArrayList<>(selectNearest(
                blockDecals.values(),
                DynamicRenderScene.MAX_GPU_BLOCK_DECALS,
                effectiveFrameState,
                DynamicRenderSceneCollector::blockDecalPriorityPoint
        ));
        /*
         * Open-addressed GPU slots depend on insertion order when coordinates
         * collide. Canonical BlockPos order keeps identical visible sets byte-
         * identical across vanilla traversal changes, so dirty-range upload
         * tracks real decal changes instead of rebuilding collision chains.
         */
        selectedBlockDecals.sort(Comparator.comparingLong(DynamicRenderScene.BlockDecal::stableId));
        List<DynamicRenderScene.WeatherColumn> selectedWeatherColumns = selectNearest(
                weatherColumns,
                limits.maxWeatherColumns(),
                effectiveFrameState,
                DynamicRenderSceneCollector::weatherPriorityPoint
        );
        List<DynamicRenderScene.CelestialBody> selectedCelestialBodies =
                firstValues(celestialBodies.values(), limits.maxCelestialBodies());
        List<DynamicRenderScene.SceneLight> selectedLights = selectNearest(
                lights.values(),
                limits.maxLights(),
                effectiveFrameState,
                DynamicRenderSceneCollector::lightPriorityPoint
        );
        DynamicRenderScene.EnvironmentState selectedEnvironmentState = environmentState;

        DynamicRenderScene scene = new DynamicRenderScene(
                peekNextRevision(),
                selectedPrimitives,
                selectedParticles,
                selectedBeams,
                selectedCelestialBodies,
                selectedLights,
                selectedWeatherColumns,
                selectedEnvironmentState,
                VanillaLightmapState.unknown(),
                selectedModelInstances,
                selectedBlockDecals
        );
        Summary summary = new Summary(
                scene.hasSameRenderPayload(lastDrainedScene) ? 0L : scene.revision(),
                selectedPrimitives.size(),
                selectedAnalyticPrimitives.size(),
                selectedTlasPrimitives.size(),
                selectedParticles.size(),
                selectedBeams.size(),
                selectedCelestialBodies.size(),
                selectedLights.size(),
                selectedWeatherColumns.size(),
                environmentState.hasRenderContent() ? 1 : 0,
                Math.max(0, primitives.size() - selectedPrimitives.size()),
                Math.max(0, analyticCandidates.size() - selectedAnalyticPrimitives.size()),
                Math.max(0, tlasCandidates.size() - selectedTlasPrimitives.size()),
                Math.max(0, particles.size() - selectedParticles.size()),
                Math.max(0, beams.size() - selectedBeams.size()),
                Math.max(0, celestialBodies.size() - selectedCelestialBodies.size()),
                Math.max(0, lights.size() - selectedLights.size()),
                Math.max(0, weatherColumns.size() - selectedWeatherColumns.size()),
                false
        );
        if (scene.hasSameRenderPayload(lastDrainedScene)) {
            clearPending();
            lastDrainSummary = summary;
            return DynamicRenderScene.empty();
        }
        long committedRevision = nextRevision();
        if (committedRevision != scene.revision()) {
            scene = new DynamicRenderScene(
                    committedRevision,
                    selectedPrimitives,
                    selectedParticles,
                    selectedBeams,
                    selectedCelestialBodies,
                    selectedLights,
                    selectedWeatherColumns,
                    selectedEnvironmentState,
                    VanillaLightmapState.unknown(),
                    selectedModelInstances,
                    selectedBlockDecals
            );
            summary = new Summary(
                    committedRevision,
                    selectedPrimitives.size(),
                    selectedAnalyticPrimitives.size(),
                    selectedTlasPrimitives.size(),
                    selectedParticles.size(),
                    selectedBeams.size(),
                    selectedCelestialBodies.size(),
                    selectedLights.size(),
                    selectedWeatherColumns.size(),
                    environmentState.hasRenderContent() ? 1 : 0,
                    Math.max(0, primitives.size() - selectedPrimitives.size()),
                    Math.max(0, analyticCandidates.size() - selectedAnalyticPrimitives.size()),
                    Math.max(0, tlasCandidates.size() - selectedTlasPrimitives.size()),
                    Math.max(0, particles.size() - selectedParticles.size()),
                    Math.max(0, beams.size() - selectedBeams.size()),
                    Math.max(0, celestialBodies.size() - selectedCelestialBodies.size()),
                    Math.max(0, lights.size() - selectedLights.size()),
                    Math.max(0, weatherColumns.size() - selectedWeatherColumns.size()),
                    false
            );
        }
        clearPending();
        lastDrainSummary = summary;
        lastDrainedHadRenderContent = scene.hasRenderContent();
        lastDrainedScene = scene;
        return scene;
    }

    public synchronized int pendingElements() {
        return totalPendingElements();
    }

    public synchronized Summary lastDrainSummary() {
        return lastDrainSummary;
    }

    public synchronized void reset() {
        clearPending();
        nextRevision = 1L;
        lastDrainedHadRenderContent = false;
        lastDrainedScene = DynamicRenderScene.empty();
        lastDrainSummary = Summary.empty();
    }

    synchronized void discardPending() {
        clearPending();
        lastDrainSummary = Summary.empty();
    }

    private void beginContentUpdate() {
        if (clearRequested) {
            clearRequested = false;
        }
        dirty = true;
    }

    private void clearPending() {
        primitives.clear();
        modelInstances.clear();
        particles.clear();
        beams.clear();
        blockDecals.clear();
        weatherColumns.clear();
        celestialBodies.clear();
        lights.clear();
        environmentState = DynamicRenderScene.EnvironmentState.unknown();
        clearRequested = false;
        dirty = false;
        frameCollectionActive = false;
    }

    synchronized void rememberRetainedRenderContent(boolean retainedRenderContent) {
        lastDrainedHadRenderContent = retainedRenderContent;
    }

    private int totalPendingElements() {
        return primitives.size()
                + modelInstances.size()
                + particles.size()
                + beams.size()
                + blockDecals.size()
                + celestialBodies.size()
                + lights.size()
                + weatherColumns.size()
                + (environmentState.hasRenderContent() ? 1 : 0);
    }

    private long nextRevision() {
        if (nextRevision == Long.MAX_VALUE) {
            nextRevision = 1L;
        }
        return nextRevision++;
    }

    private long peekNextRevision() {
        return nextRevision == Long.MAX_VALUE ? 1L : nextRevision;
    }

    private static <T> List<T> selectNearest(
            Iterable<T> values,
            int limit,
            RendererFrameState frameState,
            PriorityPointFactory<T> pointFactory
    ) {
        if (limit <= 0) {
            return List.of();
        }
        ArrayList<T> candidates = new ArrayList<>();
        for (T value : values) {
            candidates.add(value);
        }
        if (candidates.size() <= limit) {
            return List.copyOf(candidates);
        }
        if (frameState.valid()) {
            candidates.sort(Comparator.comparingDouble(value ->
                    squaredDistance(pointFactory.point(value), frameState)));
        }
        return List.copyOf(candidates.subList(0, limit));
    }

    private static <T> List<T> firstValues(Iterable<T> values, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        /*
         * `limit` is a GPU capacity (16K for model slots), not evidence that
         * the current frame contains that many values. Reserving it for the
         * usual handful of entities allocated a 16K reference array every
         * frame. Preserve the bounded handoff while reserving only known input
         * cardinality, like UE's dirty upload batches.
         */
        int initialCapacity = values instanceof Collection<?> collection
                ? Math.min(limit, collection.size())
                : Math.min(limit, 16);
        ArrayList<T> selected = new ArrayList<>(initialCapacity);
        for (T value : values) {
            if (selected.size() >= limit) {
                break;
            }
            selected.add(value);
        }
        return List.copyOf(selected);
    }

    private static PriorityPoint primitivePriorityPoint(DynamicRenderScene.DynamicPrimitive primitive) {
        return new PriorityPoint(primitive.x(), primitive.y(), primitive.z());
    }

    private static PriorityPoint particlePriorityPoint(DynamicRenderScene.BillboardParticle particle) {
        return new PriorityPoint(particle.x(), particle.y(), particle.z());
    }

    private static PriorityPoint beamPriorityPoint(DynamicRenderScene.Beam beam) {
        return new PriorityPoint(
                (beam.startX() + beam.endX()) * 0.5D,
                (beam.startY() + beam.endY()) * 0.5D,
                (beam.startZ() + beam.endZ()) * 0.5D
        );
    }

    private static PriorityPoint blockDecalPriorityPoint(DynamicRenderScene.BlockDecal decal) {
        return new PriorityPoint(
                decal.blockX() + 0.5D,
                decal.blockY() + 0.5D,
                decal.blockZ() + 0.5D
        );
    }

    private static PriorityPoint weatherPriorityPoint(DynamicRenderScene.WeatherColumn column) {
        return new PriorityPoint(
                column.x() + 0.5D,
                (column.bottomY() + column.topY()) * 0.5D,
                column.z() + 0.5D
        );
    }

    private static PriorityPoint lightPriorityPoint(DynamicRenderScene.SceneLight light) {
        return new PriorityPoint(light.x(), light.y(), light.z());
    }

    private static double squaredDistance(PriorityPoint point, RendererFrameState frameState) {
        double dx = point.x() - frameState.cameraX();
        double dy = point.y() - frameState.cameraY();
        double dz = point.z() - frameState.cameraZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private interface PriorityPointFactory<T> {
        PriorityPoint point(T value);
    }

    private record PriorityPoint(double x, double y, double z) {
    }

    public record Limits(
            int maxAnalyticPrimitives,
            int maxTlasPrimitives,
            int maxParticles,
            int maxBeams,
            int maxCelestialBodies,
            int maxLights,
            int maxWeatherColumns
    ) {
        public Limits {
            requirePositive(maxAnalyticPrimitives, "maxAnalyticPrimitives");
            requirePositive(maxTlasPrimitives, "maxTlasPrimitives");
            requirePositive(maxParticles, "maxParticles");
            requirePositive(maxBeams, "maxBeams");
            requirePositive(maxCelestialBodies, "maxCelestialBodies");
            requirePositive(maxLights, "maxLights");
            requirePositive(maxWeatherColumns, "maxWeatherColumns");
        }

        public static Limits gpuDefault() {
            return new Limits(
                    DynamicRenderScene.MAX_GPU_PRIMITIVES,
                    DynamicRenderScene.MAX_TLAS_MODEL_PRIMITIVES,
                    DynamicRenderScene.MAX_GPU_PARTICLES,
                    DynamicRenderScene.MAX_GPU_BEAMS,
                    DynamicRenderScene.MAX_GPU_CELESTIAL_BODIES,
                    DynamicRenderScene.MAX_GPU_LIGHTS,
                    DynamicRenderScene.MAX_GPU_WEATHER_COLUMNS
            );
        }

        private static void requirePositive(int value, String name) {
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be positive");
            }
        }
    }

    public record Summary(
            long revision,
            int primitives,
            int analyticPrimitives,
            int tlasPrimitives,
            int particles,
            int beams,
            int celestialBodies,
            int lights,
            int weatherColumns,
            int environmentStates,
            int droppedPrimitives,
            int droppedAnalyticPrimitives,
            int droppedTlasPrimitives,
            int droppedParticles,
            int droppedBeams,
            int droppedCelestialBodies,
            int droppedLights,
            int droppedWeatherColumns,
            boolean clear
    ) {
        public Summary {
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            requireNonNegative(primitives, "primitives");
            requireNonNegative(analyticPrimitives, "analyticPrimitives");
            requireNonNegative(tlasPrimitives, "tlasPrimitives");
            requireNonNegative(particles, "particles");
            requireNonNegative(beams, "beams");
            requireNonNegative(celestialBodies, "celestialBodies");
            requireNonNegative(lights, "lights");
            requireNonNegative(weatherColumns, "weatherColumns");
            requireNonNegative(environmentStates, "environmentStates");
            requireNonNegative(droppedPrimitives, "droppedPrimitives");
            requireNonNegative(droppedAnalyticPrimitives, "droppedAnalyticPrimitives");
            requireNonNegative(droppedTlasPrimitives, "droppedTlasPrimitives");
            requireNonNegative(droppedParticles, "droppedParticles");
            requireNonNegative(droppedBeams, "droppedBeams");
            requireNonNegative(droppedCelestialBodies, "droppedCelestialBodies");
            requireNonNegative(droppedLights, "droppedLights");
            requireNonNegative(droppedWeatherColumns, "droppedWeatherColumns");
            if ((long) analyticPrimitives + tlasPrimitives != primitives) {
                throw new IllegalArgumentException("primitive split must equal total primitives");
            }
            if ((long) droppedAnalyticPrimitives + droppedTlasPrimitives != droppedPrimitives) {
                throw new IllegalArgumentException("dropped primitive split must equal total dropped primitives");
            }
        }

        public static Summary empty() {
            return new Summary(0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false);
        }

        public int droppedElements() {
            return droppedPrimitives
                    + droppedParticles
                    + droppedBeams
                    + droppedCelestialBodies
                    + droppedLights
                    + droppedWeatherColumns;
        }

        public String asLogFragment() {
            return "dynamicCollector{revision=" + revision
                    + ", primitives=" + primitives
                    + ", analyticPrimitives=" + analyticPrimitives
                    + ", tlasPrimitives=" + tlasPrimitives
                    + ", particles=" + particles
                    + ", beams=" + beams
                    + ", celestialBodies=" + celestialBodies
                    + ", lights=" + lights
                    + ", weatherColumns=" + weatherColumns
                    + ", environmentStates=" + environmentStates
                    + ", droppedPrimitives=" + droppedPrimitives
                    + ", droppedAnalyticPrimitives=" + droppedAnalyticPrimitives
                    + ", droppedTlasPrimitives=" + droppedTlasPrimitives
                    + ", droppedParticles=" + droppedParticles
                    + ", droppedBeams=" + droppedBeams
                    + ", droppedCelestialBodies=" + droppedCelestialBodies
                    + ", droppedLights=" + droppedLights
                    + ", droppedWeatherColumns=" + droppedWeatherColumns
                    + ", droppedElements=" + droppedElements()
                    + ", clear=" + clear
                    + "}";
        }

        private static void requireNonNegative(int value, String name) {
            if (value < 0) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
        }
    }
}
