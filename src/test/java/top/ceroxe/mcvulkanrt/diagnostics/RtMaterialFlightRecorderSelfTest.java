package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Anchors complete material-stage coverage and the fields used to join smoke evidence. */
public final class RtMaterialFlightRecorderSelfTest {
    private static final String CAPTURE_LOSS_EVENT_NAME = "top.ceroxe.mcvulkanrt.MaterialCaptureLoss";
    private static final long TEST_FULL_FIDELITY_EVENTS = 64L;
    private static final int OVERFLOW_ATTEMPTS = 192;
    private static final Set<String> EVENT_NAMES = Set.of(
            "top.ceroxe.mcvulkanrt.MaterialTexture",
            "top.ceroxe.mcvulkanrt.MaterialResolution",
            "top.ceroxe.mcvulkanrt.MaterialSlot",
            "top.ceroxe.mcvulkanrt.MaterialDynamicMesh",
            "top.ceroxe.mcvulkanrt.MaterialUpload",
            "top.ceroxe.mcvulkanrt.MaterialBuffer",
            "top.ceroxe.mcvulkanrt.MaterialControl"
    );
    private static final Set<String> EXPECTED_STAGES = Set.of(
            "textureLoadRequested",
            "textureDecoded",
            "textureFallback",
            "textureRegistered",
            "textureCatalogSnapshot",
            "textureAnimationAdvanced",
            "textureResolutionCacheAccess",
            "textureResolutionCacheStored",
            "textureResolutionCacheCleared",
            "blockFaceTextureResolved",
            "fluidTextureResolved",
            "modelQuadsResolved",
            "materialSlotUpdated",
            "materialSlotAllocated",
            "materialSlotReleased",
            "materialSlotsCleared",
            "materialDirtySlotsConsumed",
            "materialTrailingSlotsTrimmed",
            "dynamicMeshBuilt",
            "dynamicMeshMaterialPacked",
            "vanillaModelMaterialResolved",
            "vanillaModelMaterialSkipped",
            "materialSnapshotChanged",
            "materialUploadDeduplicated",
            "materialUploadSubmitted",
            "materialUploadCompleted",
            "materialUploadActivated",
            "materialUploadCommitted",
            "materialUploadRolledBack",
            "materialFailure",
            "materialBuffersRetired",
            "materialBufferDecision",
            "materialBufferOverflowClosed",
            "materialBuffersReleased",
            "materialOnlyDecision",
            "materialBindDeferred",
            "materialUploadAwaiting",
            "descriptorGenerationBound",
            "descriptorSetWritten"
    );

    private RtMaterialFlightRecorderSelfTest() {
    }

    public static void main(String[] arguments) throws Exception {
        verifiesHotCacheHitSamplingPolicy();
        System.setProperty("mcvulkanrt.takeoverFlightRecorder.enabled", "true");
        System.setProperty(
                "mcvulkanrt.takeoverFlightRecorder.materialMaxEvents",
                Long.toString(TEST_FULL_FIDELITY_EVENTS)
        );
        initializeDiagnosticsOutsideRecording();
        Path recordingPath = Files.createTempFile("mcvulkanrt-material-", ".jfr");
        try (Recording recording = new Recording()) {
            for (String eventName : EVENT_NAMES) {
                recording.enable(eventName).withoutThreshold();
            }
            recording.enable(CAPTURE_LOSS_EVENT_NAME).withoutThreshold();
            recording.start();
            emitEveryMaterialStage();
            emitOverflowTraffic();
            RtMaterialDiagnostics.materialFailure("overflowProbe", 9001L, 9002L, "CriticalProbe");
            recording.stop();
            recording.dump(recordingPath);
        }
        try {
            List<RecordedEvent> allEvents = RecordingFile.readAllEvents(recordingPath);
            List<RecordedEvent> events = allEvents.stream()
                    .filter(event -> EVENT_NAMES.contains(event.getEventType().getName()))
                    .toList();
            List<RecordedEvent> initialEvents = events.stream()
                    .filter(event -> event.getLong("captureSequence") <= EXPECTED_STAGES.size())
                    .toList();
            Map<String, RecordedEvent> eventsByStage = initialEvents.stream().collect(Collectors.toMap(
                    event -> event.getString("stage"),
                    Function.identity()
            ));
            require(eventsByStage.keySet().equals(EXPECTED_STAGES),
                    "material JFR stages diverged: " + eventsByStage.keySet());
            require(initialEvents.stream().allMatch(event -> event.getLong("captureSequence") > 0L),
                    "every material event must carry a global capture sequence");
            require(initialEvents.stream().allMatch(event -> event.getLong("droppedBefore") == 0L),
                    "bounded recorder dropped events inside the full-fidelity window");

            RecordedEvent decoded = eventsByStage.get("textureDecoded");
            require(decoded.getString("resourceName").equals("minecraft:textures/block/stone.png"),
                    "decoded resource identity was not preserved");
            require(decoded.getInt("imageWidth") == 32 && decoded.getInt("frameWidth") == 16,
                    "decoded atlas and animation-frame dimensions were not preserved");

            RecordedEvent modelMaterial = eventsByStage.get("vanillaModelMaterialResolved");
            require(modelMaterial.getBoolean("uvTransformWrapped"),
                    "model UV wrap semantics were not preserved");
            require(modelMaterial.getInt("foilMode") == 3,
                    "model foil mode was not preserved");

            RecordedEvent dynamicMaterial = eventsByStage.get("dynamicMeshMaterialPacked");
            require(dynamicMaterial.getBoolean("uniqueSignature"),
                    "first dynamic material signature must be recorded as unique");
            require(dynamicMaterial.getInt("foilFaces") == 7,
                    "dynamic foil-face count was not preserved");

            RecordedEvent upload = eventsByStage.get("materialUploadSubmitted");
            require(upload.getLong("dirtyFaceRecords") == 12L && upload.getLong("stagedBytes") == 17L,
                    "incremental upload evidence was not preserved");

            RecordedEvent descriptor = eventsByStage.get("descriptorSetWritten");
            require(descriptor.getInt("descriptorIndex") == 8,
                    "descriptor index was not preserved");
            require(descriptor.getLong("descriptorSet") == 0x72L,
                    "descriptor handle was not preserved");
            require(descriptor.getLong("dynamicTopLevelAccelerationStructure") == 0x74L,
                    "dynamic TLAS descriptor handle was not preserved");
            require(descriptor.getLong("texturePixelBufferBytes") == 0x79L,
                    "descriptor texture-pixel byte range was not preserved");

            RecordedEvent deferred = eventsByStage.get("materialBindDeferred");
            require(deferred.getString("reason").equals("uploadPending"),
                    "bind deferral reason was not preserved");

            verifyOverflowSampling(allEvents, events);
        } finally {
            Files.deleteIfExists(recordingPath);
        }
        System.out.println("RtMaterialFlightRecorderSelfTest passed");
    }

    private static void initializeDiagnosticsOutsideRecording() {
        /*
         * The first log emission initializes MCVulkanRT's composition root,
         * which installs the process-wide texture telemetry owner and reports
         * its missing texture. Keep that legitimate bootstrap event outside
         * the recording under test so the strict one-event-per-stage contract
         * below cannot be contaminated by class-initialization order.
         */
        RtMaterialDiagnostics.textureLoadRequested(
                "selfTestWarmup",
                "selfTestWarmup",
                "mcvulkanrt:self_test_warmup"
        );
    }

    private static void verifiesHotCacheHitSamplingPolicy() {
        require(RtMaterialDiagnostics.shouldCaptureTextureCacheAccess(true, 1L),
                "early cache hits must retain full-fidelity evidence");
        require(RtMaterialDiagnostics.shouldCaptureTextureCacheAccess(true, 4_096L),
                "the last initial cache hit must retain full-fidelity evidence");
        require(!RtMaterialDiagnostics.shouldCaptureTextureCacheAccess(true, 4_097L),
                "steady-state cache hits must not enter the JFR recorder on every voxel");
        require(RtMaterialDiagnostics.shouldCaptureTextureCacheAccess(true, 5_120L),
                "steady-state cache hits must retain deterministic sampled evidence");
        require(RtMaterialDiagnostics.shouldCaptureTextureCacheAccess(false, 4_097L),
                "cache misses must remain lossless before the recorder's own overflow policy");
    }

    private static void emitEveryMaterialStage() {
        RtMaterialDiagnostics.textureLoadRequested("sprite", "stone", "minecraft:stone");
        RtMaterialDiagnostics.textureDecoded(
                "sprite", "stone", "minecraft:textures/block/stone.png",
                32, 32, 16, 16, 256, true, 4
        );
        RtMaterialDiagnostics.textureFallback("resource", "missing", "minecraft:missing", "notFound");
        RtMaterialDiagnostics.textureRegistered(2, 3L, 4, "stone", 16, 16, 256, false, 1);
        RtMaterialDiagnostics.textureCatalogSnapshot(5L, 6, 7, 8);
        RtMaterialDiagnostics.textureAnimationAdvanced(9L, 10L, 11, 1, 12);
        RtMaterialDiagnostics.textureResolutionCacheAccess("block", true, 13, 14, 15, 16);
        RtMaterialDiagnostics.textureResolutionCacheStored("block", 17, 18, 19, 20);
        RtMaterialDiagnostics.textureResolutionCacheCleared("block", "reload", 21, 22);
        RtMaterialDiagnostics.blockFaceTextureResolved(23, 2, "bakedQuad", 24, true, 3, true, false);
        RtMaterialDiagnostics.fluidTextureResolved(25, 3, 8, true, false, "flowing", 26, true, false);
        RtMaterialDiagnostics.modelQuadsResolved(27, "bakedModel", 2, 28, 29, false, true);
        RtMaterialDiagnostics.materialSlotUpdated(
                1, false, true, "reuse", 30, 31, 32, 33, 34, 35, 36, 37, 38, 39
        );
        RtMaterialDiagnostics.materialSlotAllocated(2, true, false, 40, 41, 42, 43, 44, 45, 46, 47);
        RtMaterialDiagnostics.materialSlotReleased(2, 48, 49, 50, 51, 52, 53, 54);
        RtMaterialDiagnostics.materialSlotsCleared(55, 56, 57, 58);
        RtMaterialDiagnostics.materialDirtySlotsConsumed(59, 60, 61);
        RtMaterialDiagnostics.materialTrailingSlotsTrimmed(62, 63, 64, 65, 66, 67);
        RtMaterialDiagnostics.dynamicMeshBuilt("entity", 68L, 69L, 2, 70, 71, 72, 73L);
        RtMaterialDiagnostics.dynamicMeshMaterialPacked(
                "entity", 74L, 75L, 76L, 2, 77, 8, 9, 10, 11, 12, 7, 1, 13, 78, 79
        );
        RtMaterialDiagnostics.vanillaModelMaterialResolved(
                "entityTranslucent", "sampler0", "minecraft:stone", 80, 81, true, true,
                RtBlendMode.TRANSLUCENT, 82, 3, 83, false, true, true, 84, true
        );
        RtMaterialDiagnostics.vanillaModelMaterialSkipped("missing", "missingSampler0");
        RtMaterialDiagnostics.materialSnapshotChanged(
                "worldTlas", 85L, 86, 87, 88, 89, 90, 91, 92, 93L, 94, 95, 96
        );
        RtMaterialDiagnostics.materialUploadDeduplicated(97L, 98L, 99, 100);
        RtMaterialDiagnostics.materialUploadSubmitted(
                101L, 102L, 10, 11, 12, 13, true, false, true, 4,
                11L, 12L, 13L, 14L, 17L, 18L, 19L, 20L, 21L, 1.25, 2.5
        );
        RtMaterialDiagnostics.materialUploadCompleted(
                103L, 104L, 105L, true, false, 106L,
                1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 107L
        );
        RtMaterialDiagnostics.materialUploadActivated(108L, 109L, true, false, 110L);
        RtMaterialDiagnostics.materialUploadCommitted(111L, 112L, 113L, true, false, 114L);
        RtMaterialDiagnostics.materialUploadRolledBack(115L, 116L, true, "submitFailed");
        RtMaterialDiagnostics.materialFailure("upload", 117L, 118L, "VkException");
        RtMaterialDiagnostics.materialBuffersRetired(119L, 3);
        RtMaterialDiagnostics.materialBufferDecision(
                true, true, 120L, 121L, 122L, 123L, 124L, 125L, 126L, 127L, 2, true, false
        );
        RtMaterialDiagnostics.materialBufferOverflowClosed(128L, 129L, 130L, 131L);
        RtMaterialDiagnostics.materialBuffersReleased(132L, 2, 3, 4);
        RtMaterialDiagnostics.materialOnlyDecision("bind", 133L, 134L, 135L, 136L);
        RtMaterialDiagnostics.materialBindDeferred("world", "uploadPending", 137L, 138L);
        RtMaterialDiagnostics.materialUploadAwaiting("world", 139L, 140L);
        RtMaterialDiagnostics.descriptorGenerationBound("world", 141L, 142L, 0x70L, true, 143L, 144L, 145L, 146L);
        RtMaterialDiagnostics.descriptorSetWritten(
                147L, 8, 0x72L, 0x73L, 0x74L, 0x75L, 0x76L, 0x77L, 0x78L, 0x79L, 0x7AL, 0x7BL, 0x79L
        );
    }

    private static void emitOverflowTraffic() {
        for (int index = 0; index < OVERFLOW_ATTEMPTS; index++) {
            RtMaterialDiagnostics.textureAnimationAdvanced(index, index, 1, 1, 16);
        }
    }

    private static void verifyOverflowSampling(
            List<RecordedEvent> allEvents,
            List<RecordedEvent> materialEvents
    ) {
        long initialEventCount = EXPECTED_STAGES.size();
        long lastOverflowSequence = initialEventCount + OVERFLOW_ATTEMPTS;
        long expectedOverflowCaptures = 0L;
        for (long captureSequence = initialEventCount + 1L;
             captureSequence <= lastOverflowSequence;
             captureSequence++) {
            if (captureSequence <= TEST_FULL_FIDELITY_EVENTS
                    || ((captureSequence - TEST_FULL_FIDELITY_EVENTS) & 63L) == 0L) {
                expectedOverflowCaptures++;
            }
        }

        List<RecordedEvent> sampledOverflow = materialEvents.stream()
                .filter(event -> "textureAnimationAdvanced".equals(event.getString("stage")))
                .filter(event -> event.getLong("captureSequence") > initialEventCount)
                .toList();
        require(sampledOverflow.size() == expectedOverflowCaptures,
                "overflow sampling count diverged: expected=" + expectedOverflowCaptures
                        + ", actual=" + sampledOverflow.size());
        require(sampledOverflow.stream().anyMatch(event -> event.getLong("droppedBefore") > 0L),
                "sampled overflow events must expose prior intentional capture loss");

        List<RecordedEvent> criticalOverflow = materialEvents.stream()
                .filter(event -> "materialFailure".equals(event.getString("stage")))
                .filter(event -> event.getLong("captureSequence") > lastOverflowSequence)
                .toList();
        require(criticalOverflow.size() == 1,
                "critical material evidence must bypass overflow sampling");

        List<RecordedEvent> lossEvents = allEvents.stream()
                .filter(event -> CAPTURE_LOSS_EVENT_NAME.equals(event.getEventType().getName()))
                .toList();
        require(!lossEvents.isEmpty(), "overflow sampling must publish capture-loss evidence");
        require(lossEvents.stream().mapToLong(event -> event.getLong("droppedEventsLowerBound")).max().orElse(0L) > 0L,
                "capture-loss evidence must report a positive dropped lower bound");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
