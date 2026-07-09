package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Hardware-backed GPU-resident throughput gate.
 *
 * <p>The visual stress gates intentionally read pixels back to the CPU, which is
 * useful for correctness but measures PCIe/JVM synchronization more than RTCore
 * throughput. This gate mirrors the UE-style contract used by resident render
 * graphs: verify the scene once with readback, then run the sustained phase with
 * readback disabled and assert completed GPU frames rather than Java screenshots.</p>
 */
public final class RtNativeGpuThroughputSelfTest {
    private static final int OUTPUT_WIDTH = intProperty("mcvulkanrt.rt.gpuThroughput.width", 960);
    private static final int OUTPUT_HEIGHT = intProperty("mcvulkanrt.rt.gpuThroughput.height", 540);
    private static final int SECTION_COLUMNS = intProperty("mcvulkanrt.rt.gpuThroughput.sectionColumns", 16);
    private static final int SECTION_ROWS = intProperty("mcvulkanrt.rt.gpuThroughput.sectionRows", 16);
    private static final int TOTAL_SECTIONS = SECTION_COLUMNS * SECTION_ROWS;
    private static final int WARMUP_VALID_FRAMES = intProperty("mcvulkanrt.rt.gpuThroughput.warmupFrames", 240);
    private static final int MEASURED_VALID_FRAMES = intProperty("mcvulkanrt.rt.gpuThroughput.measuredFrames", 1800);
    private static final int MAX_INITIAL_PUMP_FRAMES = intProperty("mcvulkanrt.rt.gpuThroughput.maxInitialPumpFrames", 2400);
    private static final int MAX_DRAIN_PUMP_FRAMES = intProperty("mcvulkanrt.rt.gpuThroughput.maxDrainPumpFrames", 12000);
    private static final double MIN_COMPLETED_FPS = doubleProperty("mcvulkanrt.rt.gpuThroughput.minCompletedFps", 1000.0D);
    private static final int BLOCK_STATE_ID = 1;
    private static final int CUTOUT_TEXTURE_SIZE = 8;
    private static final String CUTOUT_TEXTURE = "mcvulkanrt:selftest/throughput_cutout";
    private static final Path SNAPSHOT_PATH =
            Path.of(System.getProperty("java.io.tmpdir"), "mcvulkanrt-native-gpu-throughput-diagnostic.png");

    private RtNativeGpuThroughputSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        try (RtTextureCatalog.TestTextureScope textures = RtTextureCatalog.installTestTexturesForSelfTest(testTextures())) {
            VulkanRtCapabilityProbe.Result capability = VulkanRtCapabilityProbe.capture();
            require(
                    capability.hardwareRayTracingReady(),
                    "native GPU throughput gate requires production RT hardware: " + capability.summary()
            );

            RtFrameSnapshot diagnostic = runDiagnosticReadback(capability, textures);
            writeSnapshotPng(diagnostic, SNAPSHOT_PATH);
            RtNativeStressGuards.assertFrameNotPathological(diagnostic, "GPU throughput diagnostic scene");

            ThroughputResult result = runGpuOnlyThroughput(capability, textures);
            require(
                    result.averageCompletedFps() >= MIN_COMPLETED_FPS,
                    "GPU-only RT throughput is below the 1000+ fps gate"
                            + ", averageCompletedFps=" + result.averageCompletedFps()
                            + ", minCompletedFps=" + MIN_COMPLETED_FPS
                            + ", completedFrames=" + result.completedFrames()
                            + ", submittedFrames=" + result.submittedFrames()
                            + ", elapsedMillis=" + result.elapsedNanos() / 1_000_000L
                            + ", activity=" + result.activity().asLogFragment()
                            + ", readiness=" + result.readiness().asLogFragment()
                            + ", summary=" + result.summary().asLogFragment()
            );

            System.out.println("RtNativeGpuThroughputSelfTest passed: sections=" + TOTAL_SECTIONS
                    + ", output=" + OUTPUT_WIDTH + "x" + OUTPUT_HEIGHT
                    + ", submittedFrames=" + result.submittedFrames()
                    + ", completedFrames=" + result.completedFrames()
                    + ", averageCompletedFps=" + result.averageCompletedFps()
                    + ", diagnostic=" + diagnostic.asLogFragment()
                    + ", diagnosticPng=" + SNAPSHOT_PATH
                    + ", activity=" + result.activity().asLogFragment()
                    + ", readiness=" + result.readiness().asLogFragment());
        }
    }

    private static RtFrameSnapshot runDiagnosticReadback(
            VulkanRtCapabilityProbe.Result capability,
            RtTextureCatalog.TestTextureScope textures
    ) throws InterruptedException {
        Map<String, String> previous = installProperties(true);
        try (GuardedRtCore rtCore = GuardedRtCore.production()) {
            rtCore.acceptCapability(capability);
            requireReady(rtCore, "diagnostic readback");
            rtCore.acceptFrameUpdate(initialUpdate(textures, frameState(1L)));
            return pumpUntilStrictVisualSnapshot(rtCore, 2L, "GPU throughput diagnostic readback");
        } finally {
            restoreProperties(previous);
        }
    }

    private static ThroughputResult runGpuOnlyThroughput(
            VulkanRtCapabilityProbe.Result capability,
            RtTextureCatalog.TestTextureScope textures
    ) throws InterruptedException {
        Map<String, String> previous = installProperties(false);
        try (GuardedRtCore rtCore = GuardedRtCore.production()) {
            rtCore.acceptCapability(capability);
            requireReady(rtCore, "GPU-only throughput");
            rtCore.acceptFrameUpdate(initialUpdate(textures, frameState(1L)));
            pumpUntilReady(rtCore, 2L, "GPU-only throughput initial scene");

            for (int frame = 0; frame < WARMUP_VALID_FRAMES; frame++) {
                rtCore.acceptFrameUpdate(emptyUpdate(10_000L + frame));
            }
            drainPendingFrames(rtCore, 20_000L, "GPU-only throughput warmup drain");

            long startDispatches = rtCore.runtimeActivity().frameDispatches();
            long startNanos = System.nanoTime();
            for (int frame = 0; frame < MEASURED_VALID_FRAMES; frame++) {
                rtCore.acceptFrameUpdate(emptyUpdate(30_000L + frame));
            }
            drainPendingFrames(rtCore, 40_000L, "GPU-only throughput measured drain");
            long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);

            long submittedFrames = rtCore.runtimeActivity().frameDispatches() - startDispatches;
            long completedFrames = submittedFrames;
            require(
                    completedFrames > 0L && submittedFrames > 0L,
                    "GPU-only throughput gate did not submit and complete RT frames"
                            + ", completedFrames=" + completedFrames
                            + ", submittedFrames=" + submittedFrames
                            + ", summary=" + rtCore.summary().asLogFragment()
            );
            require(
                    !rtCore.runtimeActivity().pendingFrame(),
                    "GPU-only throughput gate ended with uncompleted RT submissions"
                            + ", completedFrames=" + completedFrames
                            + ", submittedFrames=" + submittedFrames
                            + ", activity=" + rtCore.runtimeActivity().asLogFragment()
                            + ", summary=" + rtCore.summary().asLogFragment()
            );
            refreshBackendSummary(rtCore, 50_000L);
            return new ThroughputResult(
                    completedFrames,
                    submittedFrames,
                    elapsedNanos,
                    completedFrames * 1_000_000_000.0D / elapsedNanos,
                    rtCore.runtimeActivity(),
                    rtCore.sceneReadiness(),
                    rtCore.summary()
            );
        } finally {
            restoreProperties(previous);
        }
    }

    private static void refreshBackendSummary(GuardedRtCore rtCore, long sequenceBase) {
        for (int frame = 0; frame < 128; frame++) {
            rtCore.acceptFrameUpdate(unavailableEmptyUpdate(sequenceBase + frame));
            requireReady(rtCore, "GPU throughput summary refresh");
        }
    }

    private static RendererFrameUpdate initialUpdate(
            RtTextureCatalog.TestTextureScope textures,
            RendererFrameState frameState
    ) {
        Map<SectionKey, SectionTriangleMesh> meshes = buildMeshes(textures);
        SceneDatabase database = new SceneDatabase();
        Map<ChunkKey, List<SectionVoxelSnapshot>> sectionsByChunk = new LinkedHashMap<>();
        for (SectionKey key : meshes.keySet()) {
            sectionsByChunk
                    .computeIfAbsent(key.chunkKey(), ignored -> new ArrayList<>())
                    .add(filledSection(key));
        }
        for (Map.Entry<ChunkKey, List<SectionVoxelSnapshot>> entry : sectionsByChunk.entrySet()) {
            int minY = entry.getValue().stream()
                    .mapToInt(section -> section.key().y())
                    .min()
                    .orElse(0);
            database.replaceChunkSnapshot(new ChunkSnapshot(entry.getKey(), minY, entry.getValue()));
        }
        SceneUpdateBatch batch = database.drainPendingUpdates();
        SectionMaterialCache.ApplyResult material = new SectionMaterialCache().apply(batch);
        SectionGeometryCache.ApplyResult geometry = new SectionGeometryCache().apply(
                material.encodedSections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        SectionMeshCache.ApplyResult meshResult = new SectionMeshCache().applyPrepared(
                meshes,
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        require(meshResult.trianglesInBatch() > 0, "GPU throughput scene must submit visible triangles");
        return new RendererFrameUpdate(
                batch,
                material,
                geometry,
                meshResult,
                frameState,
                throughputBacklog()
        );
    }

    private static Map<SectionKey, SectionTriangleMesh> buildMeshes(RtTextureCatalog.TestTextureScope textures) {
        Map<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        int cutoutTextureId = textures.textureId(CUTOUT_TEXTURE);
        for (int y = 0; y < SECTION_ROWS; y++) {
            for (int x = 0; x < SECTION_COLUMNS; x++) {
                SectionKey key = new SectionKey(x, y, 0);
                int pattern = Math.floorMod(x * 31 + y * 17, 11);
                boolean liquid = pattern == 0 || pattern == 5;
                boolean cutout = pattern == 3 || pattern == 7;
                int rgb = switch (pattern % 5) {
                    case 0 -> 0x4C8BE8;
                    case 1 -> 0x58A84B;
                    case 2 -> 0xA0A0A0;
                    case 3 -> 0x6FBF62;
                    default -> 0xD0C070;
                };
                meshes.put(key, sectionQuad(
                        key,
                        liquid ? 8 : 0,
                        liquid,
                        cutout,
                        cutout ? cutoutTextureId : 0,
                        SectionVoxelSnapshot.packMapColorAndLight(rgb, 15, liquid ? 0 : 2)
                ));
            }
        }
        return Map.copyOf(meshes);
    }

    private static SectionTriangleMesh sectionQuad(
            SectionKey key,
            int fluidAmount,
            boolean liquid,
            boolean alphaCutout,
            int textureId,
            int packedMapColorAndLight
    ) {
        int flags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        if (liquid) {
            flags |= SectionVoxelSnapshot.FLAG_LIQUID;
        }
        return new SectionTriangleMesh(
                key,
                new short[]{
                        fixed(0.0F), fixed(0.0F), fixed(16.0F),
                        fixed(16.0F), fixed(0.0F), fixed(16.0F),
                        fixed(16.0F), fixed(16.0F), fixed(16.0F),
                        fixed(0.0F), fixed(16.0F), fixed(16.0F),
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{BLOCK_STATE_ID},
                new byte[]{(byte) fluidAmount},
                new byte[]{(byte) FaceDirection.POSITIVE_Z.ordinal()},
                new int[]{packedMapColorAndLight},
                new byte[]{0},
                new byte[]{(byte) flags},
                new int[]{textureId},
                new int[]{RtTextureCatalog.packUv16(0.0F, 0.0F)},
                new int[]{RtTextureCatalog.packUv16(1.0F, 0.0F)},
                new int[]{RtTextureCatalog.packUv16(1.0F, 1.0F)},
                new int[]{RtTextureCatalog.packUv16(0.0F, 1.0F)},
                new byte[]{(byte) (alphaCutout ? 1 : 0)},
                new byte[]{(byte) (alphaCutout ? 1 : 0)}
        );
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] emissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(ids, BLOCK_STATE_ID);
        Arrays.fill(mapColors, SectionVoxelSnapshot.packMapColorAndLight(0x80A080, 15, 0));
        Arrays.fill(flags, (byte) (SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN));
        return new SectionVoxelSnapshot(key, ids, fluids, mapColors, emissions, flags, false, false);
    }

    private static RtFrameSnapshot pumpUntilStrictVisualSnapshot(
            GuardedRtCore rtCore,
            long minimumSequence,
            String label
    ) throws InterruptedException {
        RtFrameSnapshot snapshot = null;
        long strictReadyMinimumSequence = -1L;
        for (int frame = 0; frame < MAX_INITIAL_PUMP_FRAMES; frame++) {
            long sequence = minimumSequence + frame;
            rtCore.acceptFrameUpdate(emptyUpdate(sequence));
            snapshot = rtCore.latestFrameSnapshot();
            RtSceneReadiness readiness = rtCore.sceneReadiness();
            String strictReason = readiness.frameDispatchBlockReason(throughputBacklog());
            if (RtSceneReadiness.READY_REASON.equals(strictReason) && strictReadyMinimumSequence < 0L) {
                strictReadyMinimumSequence = sequence;
            }
            if (strictReadyMinimumSequence >= 0L
                    && snapshot != null
                    && snapshot.frameStateSequence() >= strictReadyMinimumSequence) {
                return snapshot;
            }
            requireReady(rtCore, label);
        }
        throw new AssertionError(label + " did not produce a fresh RT readback"
                + ", snapshot=" + (snapshot == null ? "none" : snapshot.asLogFragment())
                + ", strictReadyMinimumSequence=" + strictReadyMinimumSequence
                + ", activity=" + rtCore.runtimeActivity().asLogFragment()
                + ", readiness=" + rtCore.sceneReadiness().asLogFragment()
                + ", backlog=" + throughputBacklog().asLogFragment()
                + ", summary=" + rtCore.summary().asLogFragment());
    }

    private static void pumpUntilReady(
            GuardedRtCore rtCore,
            long minimumSequence,
            String label
    ) throws InterruptedException {
        long strictReadyMinimumSequence = -1L;
        for (int frame = 0; frame < MAX_INITIAL_PUMP_FRAMES; frame++) {
            long sequence = minimumSequence + frame;
            rtCore.acceptFrameUpdate(emptyUpdate(sequence));
            RtSceneReadiness readiness = rtCore.sceneReadiness();
            RtCore.RuntimeActivity activity = rtCore.runtimeActivity();
            if (RtSceneReadiness.READY_REASON.equals(readiness.frameDispatchBlockReason(throughputBacklog()))
                    && strictReadyMinimumSequence < 0L) {
                strictReadyMinimumSequence = sequence;
            }
            if (strictReadyMinimumSequence >= 0L
                    && activity.latestCompletedFrameStateSequence() >= strictReadyMinimumSequence) {
                return;
            }
            requireReady(rtCore, label);
        }
        throw new AssertionError(label + " did not reach a ready GPU-only RT scene"
                + ", activity=" + rtCore.runtimeActivity().asLogFragment()
                + ", strictReadyMinimumSequence=" + strictReadyMinimumSequence
                + ", readiness=" + rtCore.sceneReadiness().asLogFragment()
                + ", summary=" + rtCore.summary().asLogFragment());
    }

    private static void drainPendingFrames(
            GuardedRtCore rtCore,
            long sequenceBase,
            String label
    ) {
        for (int frame = 0; frame < MAX_DRAIN_PUMP_FRAMES; frame++) {
            RtCore.RuntimeActivity activity = rtCore.runtimeActivity();
            if (!activity.pendingFrame()) {
                return;
            }
            rtCore.acceptFrameUpdate(unavailableEmptyUpdate(sequenceBase + frame));
            requireReady(rtCore, label);
        }
        throw new AssertionError(label + " did not drain pending GPU frames"
                + ", activity=" + rtCore.runtimeActivity().asLogFragment()
                + ", readiness=" + rtCore.sceneReadiness().asLogFragment()
                + ", summary=" + rtCore.summary().asLogFragment());
    }

    private static RendererFrameState frameState(long sequence) {
        return new RendererFrameState(
                sequence,
                true,
                OUTPUT_WIDTH,
                OUTPUT_HEIGHT,
                SECTION_COLUMNS * 8.0D,
                SECTION_ROWS * 8.0D,
                72.0D,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.7320508F,
                1.7320508F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                true
        );
    }

    private static SceneUpdateBatch emptyBatch() {
        return new SceneUpdateBatch(
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                false,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L
        );
    }

    private static RendererFrameUpdate emptyUpdate(long sequence) {
        return RendererFrameUpdate.empty(emptyBatch(), frameState(sequence), throughputBacklog());
    }

    private static RendererFrameUpdate unavailableEmptyUpdate(long sequence) {
        return RendererFrameUpdate.empty(
                emptyBatch(),
                RendererFrameState.unavailable(sequence),
                throughputBacklog()
        );
    }

    private static RendererUpdateLoop.BacklogSnapshot throughputBacklog() {
        /*
         * The throughput scene bypasses the real MC update loop and injects
         * prepared meshes directly. Keep the same renderable-coverage contract
         * the game path would carry, otherwise the first tiny streaming TLAS can
         * masquerade as a valid diagnostic frame.
         */
        int sectionBudget = Math.max(1, Math.min(TOTAL_SECTIONS, 256));
        return new RendererUpdateLoop.BacklogSnapshot(
                0,
                0,
                0,
                0,
                sectionBudget,
                sectionBudget,
                sectionBudget,
                16,
                Math.max(16, sectionBudget),
                TOTAL_SECTIONS,
                TOTAL_SECTIONS,
                0L
        );
    }

    private static List<RtTextureCatalog.TestTexture> testTextures() {
        return List.of(new RtTextureCatalog.TestTexture(
                CUTOUT_TEXTURE,
                CUTOUT_TEXTURE_SIZE,
                CUTOUT_TEXTURE_SIZE,
                cutoutTexture()
        ));
    }

    private static int[] cutoutTexture() {
        int[] pixels = new int[CUTOUT_TEXTURE_SIZE * CUTOUT_TEXTURE_SIZE];
        for (int y = 0; y < CUTOUT_TEXTURE_SIZE; y++) {
            for (int x = 0; x < CUTOUT_TEXTURE_SIZE; x++) {
                boolean leaf = (x + y) % 3 != 0;
                pixels[y * CUTOUT_TEXTURE_SIZE + x] = leaf
                        ? rgba8(70, 180, 72, 255)
                        : rgba8(0, 0, 0, 0);
            }
        }
        return pixels;
    }

    private static Map<String, String> installProperties(boolean readbackEnabled) {
        Map<String, String> previous = new LinkedHashMap<>();
        int sectionCapacity = Math.max(1024, TOTAL_SECTIONS * 2);
        set(previous, "mcvulkanrt.rt.output.readback.enabled", Boolean.toString(readbackEnabled));
        set(previous, "mcvulkanrt.rt.output.readback.interval", readbackEnabled ? "1" : "1000000");
        set(previous, "mcvulkanrt.rt.output.dispatchInterval", "1");
        set(previous, "mcvulkanrt.rt.output.externalSemaphore.enabled", "false");
        set(previous, "mcvulkanrt.rt.output.frameResourceRingSize", "6");
        set(previous, "mcvulkanrt.rt.output.width", Integer.toString(OUTPUT_WIDTH));
        set(previous, "mcvulkanrt.rt.output.height", Integer.toString(OUTPUT_HEIGHT));
        set(previous, "mcvulkanrt.rt.output.maxPixels", Integer.toString(OUTPUT_WIDTH * OUTPUT_HEIGHT));
        set(previous, "mcvulkanrt.rt.worldTlas.minInitialInstances", "1");
        set(previous, "mcvulkanrt.rt.worldTlas.minRebuildIntervalMillis", "0");
        set(previous, "mcvulkanrt.rt.worldTlas.minStreamingRebuildIntervalMillis", "0");
        set(previous, "mcvulkanrt.rt.worldTlas.minStreamingRevisionDelta", "1");
        set(previous, "mcvulkanrt.rt.worldTlas.minStreamingInstanceDelta", "1");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxBuildsPerFrame", "256");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxTrianglesPerFrame", "8000000");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxAsyncBuildsInFlight", "16");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxAsyncBuildSectionsInFlight", Integer.toString(sectionCapacity));
        set(previous, "mcvulkanrt.rt.sectionBlas.maxAsyncBuildBytesInFlight", "1073741824");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxPendingSections", Integer.toString(sectionCapacity));
        set(previous, "mcvulkanrt.rt.sectionBlas.maxPendingBytes", "1073741824");
        set(previous, "mcvulkanrt.rt.sectionBlas.maxCachedSections", Integer.toString(sectionCapacity));
        set(previous, "mcvulkanrt.rt.sectionBlas.maxCachedBytes", "1073741824");
        return previous;
    }

    private static void requireReady(GuardedRtCore rtCore, String label) {
        require(
                rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES,
                label + " RT core is not ready: state=" + rtCore.state()
                        + ", activity=" + rtCore.runtimeActivity().asLogFragment()
                        + ", readiness=" + rtCore.sceneReadiness().asLogFragment()
                        + ", summary=" + rtCore.summary().asLogFragment()
        );
    }

    private static void set(Map<String, String> previous, String name, String value) {
        previous.put(name, System.getProperty(name));
        System.setProperty(name, value);
    }

    private static void restoreProperties(Map<String, String> previousProperties) {
        for (Map.Entry<String, String> entry : previousProperties.entrySet()) {
            if (entry.getValue() == null) {
                System.clearProperty(entry.getKey());
            } else {
                System.setProperty(entry.getKey(), entry.getValue());
            }
        }
    }

    private static int intProperty(String name, int defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static double doubleProperty(String name, double defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            double parsed = Double.parseDouble(raw.trim());
            return parsed > 0.0D ? parsed : defaultValue;
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static void writeSnapshotPng(RtFrameSnapshot snapshot, Path path) throws IOException {
        byte[] rgba = snapshot.copyRgba8();
        BufferedImage image = new BufferedImage(snapshot.width(), snapshot.height(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < snapshot.height(); y++) {
            for (int x = 0; x < snapshot.width(); x++) {
                int rgba8 = RtFrameSnapshot.pixel(rgba, snapshot.width(), x, y);
                int argb = ((rgba8 >>> 24) & 0xff) << 24
                        | (rgba8 & 0xff) << 16
                        | ((rgba8 >>> 8) & 0xff) << 8
                        | ((rgba8 >>> 16) & 0xff);
                image.setRGB(x, y, argb);
            }
        }
        ImageIO.write(image, "png", path.toFile());
    }

    private static short fixed(float blockUnits) {
        return (short) Math.round(blockUnits * SectionTriangleMesh.POSITION_SCALE);
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xff)
                | ((green & 0xff) << 8)
                | ((blue & 0xff) << 16)
                | ((alpha & 0xff) << 24);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record ThroughputResult(
            long completedFrames,
            long submittedFrames,
            long elapsedNanos,
            double averageCompletedFps,
            RtCore.RuntimeActivity activity,
            RtSceneReadiness readiness,
            RtCore.Summary summary
    ) {
    }
}
