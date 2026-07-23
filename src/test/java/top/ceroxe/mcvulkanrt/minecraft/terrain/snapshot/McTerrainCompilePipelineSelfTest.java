package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceFact;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainCompilePipeline;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainPipelineLimits;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureFailure;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureResult;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.nio.file.Files;
import java.nio.file.Path;

/** End-to-end ownership, exact recovery, and world-generation isolation checks. */
public final class McTerrainCompilePipelineSelfTest {
    private McTerrainCompilePipelineSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        publishesOneCfrSourceThroughTheAtomicRendererLease();
        convertsOwnerCaptureFailureIntoExactVanillaRecovery();
        isolatesLateWorkerCompletionFromTheNextWorldGeneration();
        System.out.println("McTerrainCompilePipelineSelfTest passed");
    }

    private static void publishesOneCfrSourceThroughTheAtomicRendererLease() throws Exception {
        Thread owner = Thread.currentThread();
        SectionKey key = new SectionKey(4, 2, 7);
        McWorldLedger ledger = attachedLedger(owner, key);
        List<RendererWorldPublication> publications = new ArrayList<>();
        McTerrainCompilePipeline pipeline = new McTerrainCompilePipeline(
                owner, ledger, publications::add, limits(), source -> compilation(source.key())
        );
        require(pipeline.beginExtraction().isEmpty(), "fresh world must not invent recovery work");
        var report = pipeline.acceptCapture(capture(1L, key));
        require(report.capturedSources() == 1 && report.captureFailures() == 0,
                "the exact CFR source must be admitted once");
        awaitCondition(() -> pipeline.inFlightCount() == 0, "compile worker did not finish");
        pipeline.beginExtraction();

        RendererWorldPublication published = publications.getLast();
        require(published.foregroundChunkSnapshots().size() == 1
                        && published.foregroundChunkSnapshots().getFirst().sections().getFirst()
                        .key().equals(key),
                "worker output must reach the foreground partial-replacement lane");
        require(published.blockMutationSnapshots().isEmpty(),
                "ordinary CFR dirty source must not masquerade as a player mutation");
        pipeline.close();
    }

    private static void convertsOwnerCaptureFailureIntoExactVanillaRecovery() throws Exception {
        Thread owner = Thread.currentThread();
        SectionKey key = new SectionKey(8, 1, 9);
        McWorldLedger ledger = attachedLedger(owner, key);
        McTerrainCompilePipeline pipeline = new McTerrainCompilePipeline(
                owner, ledger, ignored -> { }, limits(), source -> compilation(source.key())
        );
        pipeline.beginExtraction();
        McTerrainSourceCaptureFailure failure = new McTerrainSourceCaptureFailure(
                key,
                false,
                McSectionSnapshotStage.LIGHT_CAPTURE,
                key.x() << 4,
                key.y() << 4,
                key.z() << 4,
                IllegalStateException.class.getName(),
                "intentional capture failure"
        );
        Path recordingPath = Files.createTempFile("mcvulkanrt-source-capture-", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable("top.ceroxe.mcvulkanrt.McSourceCaptureFailure").withoutThreshold();
            recording.start();
            pipeline.acceptCapture(new McTerrainSourceCaptureResult(
                    new McTerrainSourceBatch<>(2L, List.of()), List.of(failure)
            ));
            recording.stop();
            recording.dump(recordingPath);
        }
        var resync = pipeline.beginExtraction();
        require(resync.sectionCauseMasks().get(key)
                        == McTerrainResyncCause.SOURCE_CAPTURE_FAILURE.bit(),
                "owner capture failure must return to Vanilla as an exact dirty section");
        try {
            List<RecordedEvent> events = RecordingFile.readAllEvents(recordingPath);
            require(events.size() == 1, "capture failure must emit one causal JFR event");
            RecordedEvent event = events.getFirst();
            require(event.getLong("worldEpoch") == 1L
                            && event.getInt("sectionX") == key.x()
                            && event.getInt("snapshotStage")
                            == McSectionSnapshotStage.LIGHT_CAPTURE.ordinal()
                            && event.getString("message").contains("intentional"),
                    "capture JFR event lost world, section, stage, or root-cause evidence");
        } finally {
            Files.deleteIfExists(recordingPath);
        }
        pipeline.close();
    }

    private static void isolatesLateWorkerCompletionFromTheNextWorldGeneration() throws Exception {
        Thread owner = Thread.currentThread();
        SectionKey key = new SectionKey(12, 0, 3);
        McWorldLedger ledger = attachedLedger(owner, key);
        List<RendererWorldPublication> publications = new ArrayList<>();
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch compilerReturned = new CountDownLatch(1);
        McTerrainCompilePipeline oldPipeline = new McTerrainCompilePipeline(
                owner,
                ledger,
                publications::add,
                limits(),
                source -> {
                    workerEntered.countDown();
                    await(releaseWorker);
                    compilerReturned.countDown();
                    return compilation(source.key());
                }
        );
        oldPipeline.beginExtraction();
        oldPipeline.acceptCapture(capture(3L, key));
        require(workerEntered.await(5, TimeUnit.SECONDS), "old-world worker did not start");
        oldPipeline.close();

        ledger.attachWorld();
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McTerrainCompilePipeline newPipeline = new McTerrainCompilePipeline(
                owner, ledger, publications::add, limits(), source -> compilation(source.key())
        );
        newPipeline.beginExtraction();
        long newEpoch = ledger.version().worldEpoch();
        releaseWorker.countDown();
        require(compilerReturned.await(5, TimeUnit.SECONDS), "old-world worker did not return");
        newPipeline.beginExtraction();

        for (RendererWorldPublication publication : publications) {
            if (publication.worldEpoch() != newEpoch) {
                continue;
            }
            require(publication.foregroundChunkSnapshots().isEmpty()
                            && publication.blockMutationSnapshots().isEmpty(),
                    "an old-generation worker payload crossed into the new world");
        }
        newPipeline.close();
    }

    private static McWorldLedger attachedLedger(Thread owner, SectionKey key) {
        McWorldLedger ledger = new McWorldLedger(owner);
        ledger.attachWorld();
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        return ledger;
    }

    private static McTerrainSourceCaptureResult capture(long capturedNanos, SectionKey key) {
        return new McTerrainSourceCaptureResult(
                new McTerrainSourceBatch<>(
                        capturedNanos,
                        List.of(new McTerrainSourceFact<>(key, false, source(key)))
                ),
                List.of()
        );
    }

    private static McTerrainPipelineLimits limits() {
        return new McTerrainPipelineLimits(1, 4, 2, 4, 4, 4, 4, 4, 4, 1);
    }

    private static McSectionSnapshotSource source(SectionKey key) {
        FluidModel missing = new FluidModel(
                ChunkSectionLayer.TRANSLUCENT, null, null, null, null
        );
        return McSectionSnapshotSource.forTesting(
                key,
                BlockAndTintGetter.EMPTY,
                new BlockColors(),
                new FluidStateModelSet(Map.of(Fluids.WATER, missing), missing),
                McSectionLightSnapshot.uniform(key, 15, 0)
        );
    }

    private static McSectionSnapshotCompilation compilation(SectionKey key) {
        return new McSectionSnapshotCompilation(
                new SectionVoxelSnapshot(
                        key,
                        new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        true,
                        false
                ),
                new McSectionSnapshotDiagnostics(0, 0, 0, 0, 0)
        );
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for worker release");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("worker interrupted", interrupted);
        }
    }

    private static void awaitCondition(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        require(condition.getAsBoolean(), message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
