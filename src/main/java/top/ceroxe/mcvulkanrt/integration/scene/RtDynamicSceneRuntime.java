package top.ceroxe.mcvulkanrt.integration.scene;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;

/** Minecraft-facing G3 lifecycle and telemetry adapter; it owns no backend or GPU resource. */
public final class RtDynamicSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.dynamicScene";
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean ENABLED =
            RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                    || Boolean.getBoolean(ENABLE_PROPERTY);
    private static long observations;
    private static long publicationSequence;
    private static long atlasRevision;
    private static long atlasFingerprint;
    private static long lastSubmittedAtlasRevision = -1L;
    private static long lastReportNanos;
    private static boolean reportedReady;
    private static RtRenderIr lastSubmittedFrame;

    private RtDynamicSceneRuntime() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    /** Resource reload is a real texture lifecycle event even when the active world is unchanged. */
    public static synchronized long onBlockAtlasUploaded() {
        return onBlockAtlasUploaded(0L);
    }

    public static synchronized long onBlockAtlasUploaded(long contentFingerprint) {
        if (!ENABLED) return 0L;
        atlasRevision = increment(atlasRevision);
        if (contentFingerprint != 0L) {
            // The revision is already a separate generation field. Keep the exact detached
            // payload fingerprint so G4 can prove that G3 describes the same atlas bytes.
            atlasFingerprint = contentFingerprint;
        } else {
            long source = atlasFingerprint == 0L
                    ? 0xCBF2_9CE4_8422_2325L : atlasFingerprint;
            atlasFingerprint = mix(source, atlasRevision);
        }
        lastSubmittedFrame = null;
        return atlasRevision;
    }

    /** World replacement retires scene ownership but does not pretend the shared atlas reloaded. */
    public static synchronized void reset() {
        if (!ENABLED) return;
        registry().reset();
        observations = 0L;
        publicationSequence = 0L;
        lastSubmittedAtlasRevision = -1L;
        lastReportNanos = 0L;
        reportedReady = false;
        lastSubmittedFrame = null;
    }

    public static synchronized void submit(RtRenderIr frame) {
        if (!ENABLED) return;
        observations = increment(observations);
        long now = System.nanoTime();
        boolean reportDue = lastReportNanos == 0L
                || now - lastReportNanos >= REPORT_INTERVAL_NANOS;
        if (frame == null || atlasRevision == 0L) {
            if (reportDue) {
                LOGGER.info("MCVulkanRT capture-first dynamic scene: state=WAITING observations={} "
                                + "reason={}", observations,
                        frame == null ? "stable_image_ir_not_ready" : "block_atlas_not_observed");
                lastReportNanos = now;
            }
            return;
        }
        if (sameDynamicContent(frame, lastSubmittedFrame)
                && atlasRevision == lastSubmittedAtlasRevision) {
            // Keep frame causality current without manufacturing an empty API transaction. The
            // immutable resource maps remain identical; only the source-frame identity is rebound
            // to the current capture so G4 can pair it with the newest persistent snapshot.
            if (registry().rebindSourceFrame(frame.frameSequence()) == null) {
                LOGGER.error("MCVulkanRT capture-first dynamic scene: state=BLOCKED frame={} "
                                + "code=SOURCE_FRAME_REGRESSION detail=unchanged closure moved "
                                + "backwards", frame.frameSequence());
                return;
            }
            lastSubmittedFrame = frame;
            if (reportDue) reportReady(now, 0L);
            return;
        }

        long started = System.nanoTime();
        RtDynamicSceneCompileResult result;
        try {
            long nextSequence = increment(publicationSequence);
            RtDynamicSceneFrame dynamicFrame = RtDynamicSceneAdapter.adapt(
                    frame, nextSequence, nextSequence, atlasRevision, atlasFingerprint);
            result = registry().apply(dynamicFrame);
            if (result.passed()) publicationSequence = nextSequence;
        } catch (ArithmeticException | IllegalArgumentException invalidSource) {
            long elapsed = System.nanoTime() - started;
            LOGGER.error("MCVulkanRT capture-first dynamic scene: state=BLOCKED frame={} "
                            + "code=SOURCE_CONTRACT_CONFLICT detail={}",
                    frame.frameSequence(), detail(invalidSource));
            RtDynamicSceneJfrEvent.emit(registry().diagnostics(), elapsed, false);
            return;
        }
        long elapsed = System.nanoTime() - started;
        if (!result.passed()) {
            RtDynamicSceneDiagnostics diagnostics = registry().diagnostics();
            LOGGER.error("MCVulkanRT capture-first dynamic scene: state=BLOCKED sourceFrame={} "
                            + "code={} detail={} instances={} materials={} textures={} rejectedFrames={}",
                    frame.frameSequence(), result.failureCode(), result.detail(),
                    diagnostics.instanceCount(), diagnostics.materialCount(), diagnostics.textureCount(),
                    diagnostics.rejectedFrames());
            RtDynamicSceneJfrEvent.emit(diagnostics, elapsed, false);
            return;
        }
        lastSubmittedFrame = frame;
        lastSubmittedAtlasRevision = atlasRevision;
        if (!reportedReady || reportDue) reportReady(now, elapsed);
    }

    public static synchronized RtDynamicSceneDiagnostics diagnostics() {
        return registry().diagnostics();
    }

    public static synchronized RtDynamicSceneSnapshot snapshot() {
        return registry().snapshot();
    }

    public static synchronized long atlasRevision() {
        return atlasRevision;
    }

    /**
     * Camera publications are intentionally absent from G3. The capture runtime shares one
     * immutable section list until geometry changes, so reference equality is a generation token,
     * not a heuristic. Skipping here prevents camera-only frames from rebuilding and copying the
     * complete dynamic resource closure.
     */
    static boolean sameDynamicContent(RtRenderIr candidate, RtRenderIr accepted) {
        return candidate != null && accepted != null
                && candidate.sceneRevision() == accepted.sceneRevision()
                && candidate.sections() == accepted.sections();
    }

    private static void reportReady(long now, long compileNanos) {
        RtDynamicSceneDiagnostics diagnostics = registry().diagnostics();
        reportedReady = true;
        lastReportNanos = now;
        LOGGER.info("MCVulkanRT capture-first dynamic scene: state=READY frame={} "
                        + "sceneRevision={} topologyRevision={} materialRevision={} "
                        + "instances={} materials={} textures={} acceptedFrames={} rejectedFrames={} "
                        + "retiredInstances={} retiredMaterials={} retiredTextures={} compileNanos={}",
                diagnostics.frameSequence(), diagnostics.dynamicSceneRevision(),
                diagnostics.topologyRevision(), diagnostics.materialRevision(),
                diagnostics.instanceCount(), diagnostics.materialCount(), diagnostics.textureCount(),
                diagnostics.acceptedFrames(), diagnostics.rejectedFrames(),
                diagnostics.retiredInstances(), diagnostics.retiredMaterials(),
                diagnostics.retiredTextures(), compileNanos);
        RtDynamicSceneJfrEvent.emit(diagnostics, compileNanos, true);
    }

    private static RtDynamicSceneRegistry registry() {
        return RegistryHolder.INSTANCE;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private static long mix(long hash, long value) {
        return (hash ^ value) * 0x1000_0000_01B3L;
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    /** Keeps all G3 heap state absent from G0-G2 runtime profiles. */
    private static final class RegistryHolder {
        private static final RtDynamicSceneRegistry INSTANCE = new RtDynamicSceneRegistry();

        private RegistryHolder() {
        }
    }
}
