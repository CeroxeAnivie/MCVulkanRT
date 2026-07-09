package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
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
    private final LinkedHashMap<Long, DynamicRenderScene.BillboardParticle> particles = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DynamicRenderScene.Beam> beams = new LinkedHashMap<>();
    private final EnumMap<DynamicRenderScene.CelestialKind, DynamicRenderScene.CelestialBody> celestialBodies =
            new EnumMap<>(DynamicRenderScene.CelestialKind.class);
    private final LinkedHashMap<Long, DynamicRenderScene.SceneLight> lights = new LinkedHashMap<>();
    private long nextRevision = 1L;
    private boolean dirty;
    private boolean clearRequested;
    private boolean frameCollectionActive;
    private boolean lastDrainedHadRenderContent;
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

    public synchronized void beginFrameCollection() {
        /*
         * Minecraft 26.2 extracts and submits non-terrain render state as a
         * per-LevelRenderer frame collection. UE5's FRayTracingInstanceCollector
         * has the same lifetime: a frame owns the temporary dynamic RT instances
         * gathered for that view. Once a hook site opts into this mode, stale
         * facts from an older frame must not survive merely because the new frame
         * contains no entities, particles, beams, or sky facts.
         */
        primitives.clear();
        particles.clear();
        beams.clear();
        celestialBodies.clear();
        lights.clear();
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
        particles.clear();
        beams.clear();
        celestialBodies.clear();
        lights.clear();
        clearRequested = true;
        dirty = true;
    }

    public synchronized DynamicRenderScene drain(RendererFrameState frameState) {
        if (!dirty) {
            lastDrainSummary = Summary.empty();
            return DynamicRenderScene.empty();
        }

        long revision = nextRevision();
        if (clearRequested || totalPendingElements() == 0) {
            clearRequested = false;
            dirty = false;
            lastDrainedHadRenderContent = false;
            lastDrainSummary = new Summary(revision, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, true);
            return new DynamicRenderScene(revision, List.of(), List.of(), List.of(), List.of(), List.of());
        }

        RendererFrameState effectiveFrameState =
                frameState == null ? RendererFrameState.unavailable() : frameState;
        List<DynamicRenderScene.DynamicPrimitive> selectedPrimitives = selectNearest(
                primitives.values(),
                limits.maxPrimitives(),
                effectiveFrameState,
                DynamicRenderSceneCollector::primitivePriorityPoint
        );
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
        List<DynamicRenderScene.CelestialBody> selectedCelestialBodies =
                firstValues(celestialBodies.values(), limits.maxCelestialBodies());
        List<DynamicRenderScene.SceneLight> selectedLights = selectNearest(
                lights.values(),
                limits.maxLights(),
                effectiveFrameState,
                DynamicRenderSceneCollector::lightPriorityPoint
        );

        lastDrainSummary = new Summary(
                revision,
                selectedPrimitives.size(),
                selectedParticles.size(),
                selectedBeams.size(),
                selectedCelestialBodies.size(),
                selectedLights.size(),
                Math.max(0, primitives.size() - selectedPrimitives.size()),
                Math.max(0, particles.size() - selectedParticles.size()),
                Math.max(0, beams.size() - selectedBeams.size()),
                Math.max(0, celestialBodies.size() - selectedCelestialBodies.size()),
                Math.max(0, lights.size() - selectedLights.size()),
                false
        );
        clearPending();
        DynamicRenderScene scene = new DynamicRenderScene(
                revision,
                selectedPrimitives,
                selectedParticles,
                selectedBeams,
                selectedCelestialBodies,
                selectedLights
        );
        lastDrainedHadRenderContent = scene.hasRenderContent();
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
        particles.clear();
        beams.clear();
        celestialBodies.clear();
        lights.clear();
        clearRequested = false;
        dirty = false;
        frameCollectionActive = false;
    }

    synchronized void rememberRetainedRenderContent(boolean retainedRenderContent) {
        lastDrainedHadRenderContent = retainedRenderContent;
    }

    private int totalPendingElements() {
        return primitives.size() + particles.size() + beams.size() + celestialBodies.size() + lights.size();
    }

    private long nextRevision() {
        if (nextRevision == Long.MAX_VALUE) {
            nextRevision = 1L;
        }
        return nextRevision++;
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
        ArrayList<T> selected = new ArrayList<>(limit);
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
            int maxPrimitives,
            int maxParticles,
            int maxBeams,
            int maxCelestialBodies,
            int maxLights
    ) {
        public Limits {
            requirePositive(maxPrimitives, "maxPrimitives");
            requirePositive(maxParticles, "maxParticles");
            requirePositive(maxBeams, "maxBeams");
            requirePositive(maxCelestialBodies, "maxCelestialBodies");
            requirePositive(maxLights, "maxLights");
        }

        public static Limits gpuDefault() {
            return new Limits(
                    DynamicRenderScene.MAX_GPU_PRIMITIVES,
                    DynamicRenderScene.MAX_GPU_PARTICLES,
                    DynamicRenderScene.MAX_GPU_BEAMS,
                    DynamicRenderScene.MAX_GPU_CELESTIAL_BODIES,
                    DynamicRenderScene.MAX_GPU_LIGHTS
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
            int particles,
            int beams,
            int celestialBodies,
            int lights,
            int droppedPrimitives,
            int droppedParticles,
            int droppedBeams,
            int droppedCelestialBodies,
            int droppedLights,
            boolean clear
    ) {
        public Summary {
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            requireNonNegative(primitives, "primitives");
            requireNonNegative(particles, "particles");
            requireNonNegative(beams, "beams");
            requireNonNegative(celestialBodies, "celestialBodies");
            requireNonNegative(lights, "lights");
            requireNonNegative(droppedPrimitives, "droppedPrimitives");
            requireNonNegative(droppedParticles, "droppedParticles");
            requireNonNegative(droppedBeams, "droppedBeams");
            requireNonNegative(droppedCelestialBodies, "droppedCelestialBodies");
            requireNonNegative(droppedLights, "droppedLights");
        }

        public static Summary empty() {
            return new Summary(0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false);
        }

        public int droppedElements() {
            return droppedPrimitives + droppedParticles + droppedBeams + droppedCelestialBodies + droppedLights;
        }

        public String asLogFragment() {
            return "dynamicCollector{revision=" + revision
                    + ", primitives=" + primitives
                    + ", particles=" + particles
                    + ", beams=" + beams
                    + ", celestialBodies=" + celestialBodies
                    + ", lights=" + lights
                    + ", droppedPrimitives=" + droppedPrimitives
                    + ", droppedParticles=" + droppedParticles
                    + ", droppedBeams=" + droppedBeams
                    + ", droppedCelestialBodies=" + droppedCelestialBodies
                    + ", droppedLights=" + droppedLights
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
