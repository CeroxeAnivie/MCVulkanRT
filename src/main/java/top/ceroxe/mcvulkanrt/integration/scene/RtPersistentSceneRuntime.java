package top.ceroxe.mcvulkanrt.integration.scene;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;

/**
 * Optional Minecraft-facing G2 adapter. It is disabled by default so G0/G1 capture smoke has no
 * scene-compiler work; enabling it adds only the backend-neutral compiler and its diagnostics.
 */
public final class RtPersistentSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.sceneCompiler";
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean ENABLED =
            RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                    || Boolean.getBoolean(ENABLE_PROPERTY);
    private static long observations;
    private static boolean reportedReady;
    private static RtRenderIr lastSubmittedFrame;
    /**
     * Last scene closure produced from one complete stable Render IR publication.
     *
     * <p>The compiler also receives eager geometry retirements while Minecraft rebuilds a
     * section. Those internal mutations are necessary for bounded ownership, but they are not a
     * complete G2/G3 source pair and therefore must never become visible to G4. Keeping the
     * downstream publication separate lets the old immutable closure remain valid until the next
     * complete Render IR atomically replaces it.</p>
     */
    private static RtPersistentSceneSnapshot publishedClosureSnapshot;
    private static long lastReportNanos;

    private RtPersistentSceneRuntime() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static synchronized void reset() {
        if (!ENABLED) return;
        compiler().reset();
        observations = 0L;
        reportedReady = false;
        lastSubmittedFrame = null;
        publishedClosureSnapshot = null;
        lastReportNanos = 0L;
    }

    public static synchronized void submit(RtRenderIr frame) {
        if (!enabled()) return;
        observations = observations == Long.MAX_VALUE ? Long.MAX_VALUE : observations + 1L;
        long now = System.nanoTime();
        boolean reportDue = lastReportNanos == 0L
                || now - lastReportNanos >= REPORT_INTERVAL_NANOS;
        if (frame == null) {
            if (reportDue) {
                LOGGER.info("MCVulkanRT capture-first scene compiler: state=WAITING observations={} "
                                + "reason=stable_image_ir_not_ready",
                        observations);
                lastReportNanos = now;
            }
            return;
        }
        if (frame == lastSubmittedFrame && reportedReady && !reportDue) return;
        long start = System.nanoTime();
        RtSceneCompileResult result = compiler().compile(frame);
        long elapsed = System.nanoTime() - start;
        RtSceneCompilerDiagnostics diagnostics = compiler().diagnostics();
        if (!result.passed()) {
            LOGGER.error("MCVulkanRT capture-first scene compiler: state=BLOCKED frame={} "
                            + "code={} detail={} meshes={} instances={} rejectedFrames={} "
                            + "trustedReuses={} exactComparisons={} exactComparisonBytes={}",
                    frame.frameSequence(), result.failureCode(), result.detail(),
                    diagnostics.meshCount(), diagnostics.instanceCount(), diagnostics.rejectedFrames(),
                    diagnostics.trustedSectionReuses(), diagnostics.exactContentComparisons(),
                    diagnostics.exactContentComparisonBytes());
            RtPersistentSceneJfrEvent.emit(result.snapshot(), diagnostics, false);
            return;
        }
        lastSubmittedFrame = frame;
        publishedClosureSnapshot = result.snapshot();
        // The capture-first image handoff intentionally reuses one immutable IR frame while the
        // camera/scene is stationary, so frameSequence is frozen by design. Use observations for
        // the low-rate telemetry cadence; otherwise a READY compiler could become unobservable
        // after its first log line even while the client keeps submitting it.
        if (!reportedReady || reportDue) {
            reportedReady = true;
            lastReportNanos = now;
            RtPersistentSceneSnapshot snapshot = result.snapshot();
            LOGGER.info("MCVulkanRT capture-first scene compiler: state=READY frame={} "
                            + "sourceSceneRevision={} sceneRevision={} meshes={} instances={} materials={} textures={} "
                            + "residentBytes={} created={} reused={} replaced={} "
                            + "trustedReuses={} exactComparisons={} exactComparisonBytes={} "
                            + "compileNanos={}",
                    frame.frameSequence(), snapshot.sourceSceneRevision(), snapshot.sceneRevision(),
                    diagnostics.meshCount(),
                    diagnostics.instanceCount(), diagnostics.materialCount(), diagnostics.textureCount(),
                    diagnostics.residentBytes(), diagnostics.createdMeshes(), diagnostics.reusedMeshes(),
                    diagnostics.replacedMeshes(), diagnostics.trustedSectionReuses(),
                    diagnostics.exactContentComparisons(), diagnostics.exactContentComparisonBytes(),
                    elapsed);
            RtPersistentSceneJfrEvent.emit(snapshot, diagnostics, true);
        }
    }

    /** Called by the capture adapter when vanilla explicitly destroys a persistent geometry node. */
    public static synchronized void destroyIfPresent(long identity) {
        if (!enabled()) return;
        RtPersistentSceneSnapshot snapshot = compiler().snapshot();
        if (snapshot == null) return;
        RtPersistentMesh mesh = snapshot.meshes().get(identity);
        if (mesh == null) return;
        RtSceneCompileResult result = compiler().destroyGeometry(identity, mesh.revision());
        if (!result.passed()) {
            LOGGER.error("MCVulkanRT capture-first scene compiler: state=BLOCKED destroy identity={} "
                            + "code={} detail={}", identity, result.failureCode(), result.detail());
            RtPersistentSceneJfrEvent.emit(result.snapshot(), compiler().diagnostics(), false);
        }
    }

    /**
     * Reconciles all captured terrain layers as one lifecycle transaction. Present layers stay
     * resident until their newer immutable IR is compiled; absent layers are retired together.
     */
    public static synchronized void reconcileSection(long sectionNode, int presentLayers) {
        if (!enabled()) return;
        if ((presentLayers & ~7) != 0) {
            LOGGER.error("MCVulkanRT capture-first scene compiler: state=BLOCKED reconcile "
                    + "sectionNode={} presentLayers={} reason=invalid_section_lifecycle",
                    sectionNode, presentLayers);
            return;
        }
        RtPersistentSceneSnapshot snapshot = compiler().snapshot();
        if (snapshot == null) return;
        Map<Long, Long> retirements = new LinkedHashMap<>(3);
        collectAbsentLayer(snapshot, sectionNode, presentLayers,
                RtTerrainCaptureRuntime.SOLID_LAYER, 1, retirements);
        collectAbsentLayer(snapshot, sectionNode, presentLayers,
                RtTerrainCaptureRuntime.CUTOUT_LAYER, 2, retirements);
        collectAbsentLayer(snapshot, sectionNode, presentLayers,
                RtTerrainCaptureRuntime.TRANSLUCENT_LAYER, 4, retirements);
        if (retirements.isEmpty()) return;
        RtSceneCompileResult result = compiler().destroyGeometries(retirements);
        if (!result.passed()) {
            LOGGER.error("MCVulkanRT capture-first scene compiler: state=BLOCKED reconcile "
                            + "sectionNode={} presentLayers={} code={} detail={}",
                    sectionNode, presentLayers, result.failureCode(), result.detail());
            RtPersistentSceneJfrEvent.emit(result.snapshot(), compiler().diagnostics(), false);
            return;
        }
        lastSubmittedFrame = null;
    }

    private static void collectAbsentLayer(
            RtPersistentSceneSnapshot snapshot,
            long sectionNode,
            int presentLayers,
            int layerId,
            int layerBit,
            Map<Long, Long> retirements
    ) {
        if ((presentLayers & layerBit) != 0) return;
        long identity = RtTerrainCaptureRuntime.geometryIdentity(sectionNode, layerId);
        RtPersistentMesh mesh = snapshot.meshes().get(identity);
        if (mesh != null) retirements.put(identity, mesh.revision());
    }

    public static synchronized RtSceneCompilerDiagnostics diagnostics() {
        return compiler().diagnostics();
    }

    public static synchronized RtPersistentSceneSnapshot snapshot() {
        return publishedClosureSnapshot;
    }

    private static RtPersistentSceneCompiler compiler() {
        return CompilerHolder.INSTANCE;
    }

    /** Keeps G2 heap state uninitialized in the G0/G1 runtime profiles. */
    private static final class CompilerHolder {
        private static final RtPersistentSceneCompiler INSTANCE = new RtPersistentSceneCompiler();

        private CompilerHolder() {
        }
    }
}
