import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import jdk.jfr.consumer.RecordedFrame;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Streams smoke section-lifecycle events without materializing JFR JSON. */
public final class AnalyzeSectionLifecycleJfr {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.SectionLifecycle";
    private static final String SECTION_MESHER_EVENT = "top.ceroxe.mcvulkanrt.SectionMesherPhase";
    private static final String SECTION_MESHER_LOSS_EVENT = "top.ceroxe.mcvulkanrt.SectionMesherCaptureLoss";
    private static final String SECTION_TRACE_EVENT = "top.ceroxe.mcvulkanrt.SectionTrace";
    private static final String MATERIAL_SLOT_EVENT = "top.ceroxe.mcvulkanrt.MaterialSlot";
    private static final String SCENE_PUBLICATION_EVENT = "top.ceroxe.mcvulkanrt.ScenePublication";
    private static final String SECTION_BLAS_LIFECYCLE_EVENT = "top.ceroxe.mcvulkanrt.SectionBlasLifecycle";
    private static final String SECTION_BLAS_SCHEDULER_EVENT = "top.ceroxe.mcvulkanrt.SectionBlasScheduler";
    private static final String SECTION_BLAS_APPLY_PHASE_EVENT = "top.ceroxe.mcvulkanrt.SectionBlasApplyPhase";
    private static final String WORLD_TLAS_SCHEDULER_PHASE_EVENT = "top.ceroxe.mcvulkanrt.WorldTlasSchedulerPhase";
    private static final String ACCEPT_FRAME_STALL_EVENT = "top.ceroxe.mcvulkanrt.AcceptFrameStall";
    private static final String SOURCE_ADMISSION_PRESSURE_EVENT = "top.ceroxe.mcvulkanrt.SourceAdmissionPressure";
    private static final String FRAME_END_RT_CORE_EVENT = "top.ceroxe.mcvulkanrt.FrameEndRtCore";
    private static final String RENDERER_FRAME_END_STALL_EVENT = "top.ceroxe.mcvulkanrt.RendererFrameEndStall";
    private static final String GARBAGE_COLLECTION_EVENT = "jdk.GarbageCollection";
    private static final String OBJECT_ALLOCATION_SAMPLE_EVENT = "jdk.ObjectAllocationSample";

    private AnalyzeSectionLifecycleJfr() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 && args.length != 4) {
            throw new IllegalArgumentException(
                    "usage: AnalyzeSectionLifecycleJfr <recording.jfr> [sectionX sectionY sectionZ]"
            );
        }
        SectionKey inspectedSection = args.length == 4
                ? new SectionKey(
                        Integer.parseInt(args[1]),
                        Integer.parseInt(args[2]),
                        Integer.parseInt(args[3])
                )
                : null;
        ArrayList<InspectedLifecycleEvent> inspectedLifecycle = new ArrayList<>();
        Map<StageKey, StageStats> stages = new HashMap<>();
        Map<SectionKey, SectionStats> sections = new HashMap<>();
        Map<MutationRevisionKey, MutationRevisionStats> mutationRevisions = new HashMap<>();
        Map<Integer, SnapshotStats> snapshots = new HashMap<>();
        Map<Integer, MaterialSlotState> materialSlots = new HashMap<>();
        Map<Long, ScenePublicationState> scenePublications = new HashMap<>();
        BlasSubmissionStats blasSubmissions = new BlasSubmissionStats();
        SchedulerStats scheduler = new SchedulerStats();
        StallStats stalls = new StallStats();
        SectionBlasApplyPhaseStats sectionBlasApplyPhases = new SectionBlasApplyPhaseStats();
        WorldTlasSchedulerPhaseStats worldTlasSchedulerPhases = new WorldTlasSchedulerPhaseStats();
        SourceAdmissionPressureStats sourceAdmissionPressure = new SourceAdmissionPressureStats();
        FrameEndRtCoreStats frameEndRtCore = new FrameEndRtCoreStats();
        RendererFrameEndStallStats rendererFrameEndStalls = new RendererFrameEndStallStats();
        GarbageCollectionStats garbageCollections = new GarbageCollectionStats();
        MutationFlagStats mutationFlags = new MutationFlagStats();
        Map<AllocationKey, AllocationStats> allocationSamples = new HashMap<>();
        long events = 0L;
        long maxSequence = 0L;
        long maxDropped = 0L;
        long mesherEvents = 0L;
        long longestMesherNanos = 0L;
        long mesherCaptureLossLowerBound = 0L;
        MesherPhaseStats mesherPhases = new MesherPhaseStats();
        long jfrDataLossBytes = 0L;
        Map<String, OracleStats> oracleOutcomes = new HashMap<>();
        Map<SectionKey, OracleSectionStats> oracleSections = new HashMap<>();

        try (RecordingFile recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String eventName = event.getEventType().getName();
                if (OBJECT_ALLOCATION_SAMPLE_EVENT.equals(eventName)) {
                    String className = event.getClass("objectClass").getName();
                    long weight = event.getLong("weight");
                    allocationSamples.computeIfAbsent(
                            new AllocationKey(className, allocationOrigin(event)),
                            ignored -> new AllocationStats()
                    ).record(weight, event);
                    continue;
                }
                if (GARBAGE_COLLECTION_EVENT.equals(eventName)) {
                    // A GarbageCollection event spans concurrent work as well as stop-the-world
                    // phases. Labeling its wall duration as a pause inflated this smoke from the
                    // real 868 ms of STW time to 4.5 s. Use the event's explicit pause fields so
                    // this report has the same physical meaning as AnalyzeSmokeJfr.
                    garbageCollections.record(
                            event.getString("name"),
                            event.getDuration("sumOfPauses").toNanos(),
                            event.getDuration("longestPause").toNanos()
                    );
                    continue;
                }
                if (FRAME_END_RT_CORE_EVENT.equals(eventName)) {
                    frameEndRtCore.record(
                            event.getLong("totalMicros"),
                            event.getLong("publishCurrentMicros"),
                            event.getLong("observedFrameEndMicros"),
                            event.getLong("smokeProbeMicros")
                    );
                    continue;
                }
                if (RENDERER_FRAME_END_STALL_EVENT.equals(eventName)) {
                    rendererFrameEndStalls.record(event);
                    continue;
                }
                if (SECTION_MESHER_EVENT.equals(eventName)) {
                    mesherEvents++;
                    long totalNanos = event.getLong("totalNanos");
                    longestMesherNanos = Math.max(longestMesherNanos, totalNanos);
                    mesherPhases.record(
                            event.getLong("classificationNanos"),
                            event.getLong("classificationCpuNanos"),
                            event.getLong("surfaceEmissionNanos"),
                            event.getLong("surfaceEmissionCpuNanos"),
                            totalNanos,
                            event.getInt("faces"),
                            event.getInt("blockSources"),
                            event.getInt("fluidSources")
                    );
                    continue;
                }
                if (SECTION_MESHER_LOSS_EVENT.equals(eventName)) {
                    mesherCaptureLossLowerBound = Math.max(
                            mesherCaptureLossLowerBound,
                            event.getLong("droppedEventsLowerBound")
                    );
                    continue;
                }
                if (SECTION_TRACE_EVENT.equals(eventName)) {
                    String outcome = event.getString("outcome");
                    SectionKey key = new SectionKey(
                            event.getInt("sectionX"), event.getInt("sectionY"), event.getInt("sectionZ")
                    );
                    int vanillaQuads = event.getInt("vanillaQuads");
                    int rtQuads = event.getInt("rtQuads");
                    String field = event.getString("firstDifferenceField");
                    long revision = event.getLong("contentRevision");
                    oracleOutcomes.computeIfAbsent(outcome, ignored -> new OracleStats()).record(key, vanillaQuads, rtQuads, field);
                    oracleSections.computeIfAbsent(key, ignored -> new OracleSectionStats()).record(outcome, field, revision);
                    continue;
                }
                if (MATERIAL_SLOT_EVENT.equals(eventName)) {
                    int slot = event.getInt("slot");
                    String stage = event.getString("stage");
                    if ("materialSlotReleased".equals(stage)) {
                        materialSlots.remove(slot);
                    } else if (slot >= 0) {
                        materialSlots.put(slot, new MaterialSlotState(
                                event.getInt("currentFirstFace"),
                                event.getInt("currentCapacity"),
                                event.getInt("requiredFaces"),
                                stage,
                                event.getString("rangeDecision")
                        ));
                    }
                    continue;
                }
                if (SCENE_PUBLICATION_EVENT.equals(eventName)) {
                    long publicationGeneration = event.getLong("publicationGeneration");
                    scenePublications.put(publicationGeneration, new ScenePublicationState(
                            event.getLong("descriptorGeneration"),
                            event.getLong("worldTlasRevision"),
                            event.getLong("materialRevision"),
                            event.getLong("sectionMaterialRevision"),
                            event.getInt("reason")
                    ));
                    continue;
                }
                if (SECTION_BLAS_LIFECYCLE_EVENT.equals(eventName)) {
                    if ("BLAS_RECORD_SUBMIT".equals(event.getString("stage"))) {
                        blasSubmissions.record(
                                event.getLong("buildSequence"),
                                event.getInt("batchSectionCount"),
                                event.getInt("interactiveSectionCount"),
                                event.getInt("preferredSectionCount"),
                                event.getInt("gpuBatchesAhead"),
                                event.getInt("gpuSubmissionWindow"),
                                event.getStartTime().toEpochMilli() * 1_000_000L + event.getStartTime().getNano() % 1_000_000L,
                                event.getLong("elapsedNanos")
                        );
                    } else if ("GPU_COMPLETE".equals(event.getString("stage"))) {
                        blasSubmissions.recordGpuCompletion(
                                event.getLong("buildSequence"),
                                event.getLong("elapsedNanos"),
                                event.getLong("gpuExecutionNanos"),
                                event.getLong("lastNotReadyToObservationNanos"),
                                event.getLong("fenceNotReadyPolls")
                        );
                    }
                    continue;
                }
                if (SECTION_BLAS_SCHEDULER_EVENT.equals(eventName)) {
                    scheduler.record(event);
                    continue;
                }
                if (SECTION_BLAS_APPLY_PHASE_EVENT.equals(eventName)) {
                    sectionBlasApplyPhases.record(event);
                    continue;
                }
                if (WORLD_TLAS_SCHEDULER_PHASE_EVENT.equals(eventName)) {
                    worldTlasSchedulerPhases.record(event);
                    continue;
                }
                if (ACCEPT_FRAME_STALL_EVENT.equals(eventName)) {
                    stalls.record(event);
                    continue;
                }
                if (SOURCE_ADMISSION_PRESSURE_EVENT.equals(eventName)) {
                    sourceAdmissionPressure.record(event);
                    continue;
                }
                if ("jdk.DataLoss".equals(eventName)) {
                    jfrDataLossBytes += event.getLong("amount");
                    continue;
                }
                if (!EVENT_NAME.equals(eventName)) {
                    continue;
                }
                events++;
                long sequence = event.getLong("sequence");
                int stage = event.getInt("stage");
                int source = event.getInt("source");
                int outcome = event.getInt("outcome");
                SectionKey key = new SectionKey(
                        event.getInt("sectionX"), event.getInt("sectionY"), event.getInt("sectionZ")
                );
                int identity = event.getInt("snapshotIdentity");
                long generation = event.getLong("generation");
                long revision = event.getLong("contentRevision");
                long relatedGeneration = event.getLong("relatedGeneration");
                int sourceFlags = event.getInt("sourceFlags");
                int queueDepth = event.getInt("queueDepth");
                long value = event.getLong("value");
                var timestamp = event.getStartTime();
                long eventNanos = Math.addExact(
                        Math.multiplyExact(timestamp.getEpochSecond(), 1_000_000_000L),
                        timestamp.getNano()
                );
                if (key.equals(inspectedSection)) {
                    inspectedLifecycle.add(new InspectedLifecycleEvent(
                            eventNanos,
                            sequence,
                            stage,
                            source,
                            outcome,
                            identity,
                            generation,
                            revision,
                            relatedGeneration,
                            sourceFlags,
                            queueDepth,
                            value
                    ));
                }

                maxSequence = Math.max(maxSequence, sequence);
                maxDropped = Math.max(maxDropped, event.getLong("droppedBefore"));
                stages.computeIfAbsent(new StageKey(stage, source, outcome), ignored -> new StageStats())
                        .record(key, identity, queueDepth);
                mutationFlags.record(stage, key, revision, sourceFlags);
                sections.computeIfAbsent(key, ignored -> new SectionStats())
                        .record(stage, source, identity, generation, revision, sourceFlags);
                if (revision >= 0L) {
                    MutationRevisionKey mutationKey = new MutationRevisionKey(key, revision);
                    MutationRevisionStats mutation = mutationRevisions.get(mutationKey);
                    if (mutation == null && (source == 5 || (sourceFlags & 2) != 0)) {
                        mutation = new MutationRevisionStats();
                        mutationRevisions.put(mutationKey, mutation);
                    }
                    /*
                     * TLAS-bound events deliberately describe the bound publication rather than
                     * the original producer and therefore carry SOURCE_UNKNOWN. Once an earlier
                     * event has proven this key/revision is a block mutation, keep consuming its
                     * later untagged stages instead of losing the most important publication join.
                     */
                    if (mutation != null) {
                        mutation.record(
                            stage,
                            eventNanos,
                            generation,
                            relatedGeneration,
                            queueDepth,
                            value,
                            materialSlots,
                            scenePublications
                        );
                    }
                }
                if (identity != 0) {
                    snapshots.computeIfAbsent(identity, ignored -> new SnapshotStats(key))
                            .record(stage, source, generation, revision);
                }
            }
        }

        System.out.printf("lifecycle events=%d maxSequence=%d maxDropped=%d uniqueKeys=%d uniqueSnapshots=%d%n",
                events, maxSequence, maxDropped, sections.size(), snapshots.size());
        System.out.printf("mesher events=%d longestMesherMs=%.3f captureLossLowerBound=%d jfrDataLossBytes=%d%n",
                mesherEvents, longestMesherNanos / 1_000_000.0, mesherCaptureLossLowerBound, jfrDataLossBytes);
        System.out.println(mesherPhases.asLine());
        System.out.println(blasSubmissions.asLine());
        System.out.println(scheduler.asLine());
        System.out.println(stalls.asLine());
        System.out.println(sectionBlasApplyPhases.asLine());
        System.out.println(worldTlasSchedulerPhases.asLine());
        System.out.println(sourceAdmissionPressure.asLine());
        System.out.println(frameEndRtCore.asLine());
        System.out.println(rendererFrameEndStalls.asLine());
        System.out.println(garbageCollections.asLine());
        System.out.println(mutationFlags.asLine());
        System.out.println("top sampled allocations: class origin samples weightedMiB");
        allocationSamples.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<AllocationKey, AllocationStats>>comparingLong(
                                entry -> entry.getValue().weightedBytes
                        )
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(40)
                .forEach(entry -> System.out.println(entry.getKey() + " " + entry.getValue().asLine()));
        System.out.println("top allocation call chains:");
        allocationSamples.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<AllocationKey, AllocationStats>>comparingLong(
                                entry -> entry.getValue().weightedBytes
                        )
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(12)
                .forEach(entry -> System.out.println(entry.getKey() + " <- " + entry.getValue().stack));
        long oracleMismatches = oracleOutcomes.getOrDefault("geometryMismatch", OracleStats.EMPTY).events;
        long oracleMatches = oracleOutcomes.getOrDefault("geometryMatch", OracleStats.EMPTY).events;
        System.out.printf("section oracle: events=%d matches=%d mismatches=%d uniqueSections=%d%n",
                oracleOutcomes.values().stream().mapToLong(stats -> stats.events).sum(),
                oracleMatches, oracleMismatches, oracleSections.size());
        System.out.println("oracle outcome events uniqueSections maxVanillaQuads maxRtQuads firstDifferenceFields");
        oracleOutcomes.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry ->
                System.out.println(entry.getKey() + " " + entry.getValue().asLine())
        );
        System.out.println("stage source outcome events uniqueKeys uniqueSnapshots maxQueue");
        stages.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> System.out.printf("%d %d %d %d %d %d %d%n",
                        entry.getKey().stage(), entry.getKey().source(), entry.getKey().outcome(),
                        entry.getValue().events, entry.getValue().keys.size(),
                        entry.getValue().snapshotIdentities.size(), entry.getValue().maxQueue));

        Summary summary = new Summary();
        ResidencyRetirementSummary residencyRetirements = new ResidencyRetirementSummary();
        for (SectionStats section : sections.values()) {
            summary.record(section);
            residencyRetirements.record(section);
        }
        System.out.println(summary.asLine());
        System.out.println(residencyRetirements.asLine());
        System.out.println("retired-window sections: key requested cpuMesh nativeSource nativeBlas material firstUnaccountedOwner");
        sections.entrySet().stream()
                .filter(entry -> entry.getValue().residencyRetireRequests > 0)
                .sorted(Comparator
                        .<Map.Entry<SectionKey, SectionStats>>comparingInt(
                                entry -> entry.getValue().retirementCompletenessScore()
                        )
                        .thenComparing(Map.Entry::getKey))
                .limit(80)
                .forEach(entry -> System.out.println(entry.getKey() + " " + entry.getValue().retirementLine()));
        System.out.println("top repeated sections: key sourceCapture ticket supersede workStart workComplete "
                + "workSuperseded commit commitStale blas uniqueSnapshots uniqueRevisions");
        sections.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<SectionKey, SectionStats>>comparingInt(entry -> entry.getValue().repeatScore())
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(40)
                .forEach(entry -> System.out.println(entry.getKey() + " " + entry.getValue().asLine()));

        long snapshotsWithMultipleSources = snapshots.values().stream()
                .filter(SnapshotStats::hasMultipleSources).count();
        long snapshotsWithMultipleTickets = snapshots.values().stream()
                .filter(snapshot -> snapshot.tickets > 1).count();
        long snapshotsReachingBlasMoreThanOnce = snapshots.values().stream()
                .filter(snapshot -> snapshot.blas > 1).count();
        System.out.printf("snapshot joins: multipleSources=%d multipleTickets=%d multipleBlas=%d%n",
                snapshotsWithMultipleSources, snapshotsWithMultipleTickets, snapshotsReachingBlasMoreThanOnce);
        System.out.println("block mutation latency: key revision refresh->ticketMs ticket->workCompleteMs ticket->blasMs "
                + "ticket->materialSlotMs ticket->targetMs ticket->tlasBoundMs ticket->activeReadyMs "
                + "ticket->presentedMs materialRevision slot firstFace capacity faces materialHash "
                + "publication descriptor materialRevision sectionMaterialRevision firstMissingStage");
        mutationRevisions.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<MutationRevisionKey, MutationRevisionStats>>comparingLong(
                                entry -> entry.getValue().anchorNanos()
                        )
                        .thenComparing(Map.Entry::getKey))
                .forEach(entry -> System.out.println(entry.getKey().key() + " "
                        + entry.getKey().revision() + " " + entry.getValue().asLine()));
        if (inspectedSection != null) {
            printInspectedLifecycle(inspectedSection, inspectedLifecycle);
        }
    }

    private static void printInspectedLifecycle(
            SectionKey inspectedSection,
            ArrayList<InspectedLifecycleEvent> inspectedLifecycle
    ) {
        System.out.println("inspected section lifecycle: " + inspectedSection);
        if (inspectedLifecycle.isEmpty()) {
            System.out.println("no lifecycle events recorded for inspected section");
            return;
        }
        inspectedLifecycle.sort(Comparator.comparingLong(InspectedLifecycleEvent::eventNanos));
        long originNanos = inspectedLifecycle.getFirst().eventNanos();
        System.out.println("deltaMs sequence stage source outcome snapshot generation revision "
                + "relatedGeneration sourceFlags queueDepth value");
        for (InspectedLifecycleEvent event : inspectedLifecycle) {
            System.out.printf(
                    "%.3f %d %s(%d) %d %d %d %d %d %d %d %d %d%n",
                    (event.eventNanos() - originNanos) / 1_000_000.0,
                    event.sequence(),
                    stageName(event.stage()),
                    event.stage(),
                    event.source(),
                    event.outcome(),
                    event.snapshotIdentity(),
                    event.generation(),
                    event.revision(),
                    event.relatedGeneration(),
                    event.sourceFlags(),
                    event.queueDepth(),
                    event.value()
            );
        }
    }

    private static String stageName(int stage) {
        return switch (stage) {
            case 1 -> "SOURCE_CAPTURED";
            case 2 -> "SOURCE_PUBLISHED";
            case 3 -> "SOURCE_REJECTED";
            case 4 -> "INBOX_DRAINED";
            case 5 -> "SCENE_PUBLISHED";
            case 6 -> "CPU_TICKET";
            case 7 -> "CPU_QUEUE_SUBMIT";
            case 8 -> "CPU_QUEUE_SUPERSEDE";
            case 9 -> "CPU_WORK_START";
            case 10 -> "CPU_WORK_COMPLETE";
            case 11 -> "CPU_WORK_SUPERSEDED";
            case 12 -> "CPU_COMMIT";
            case 13 -> "CPU_COMMIT_STALE";
            case 14 -> "BLAS_ENQUEUE";
            case 15 -> "CPU_INPUT_COALESCED";
            case 16 -> "SOURCE_ADMITTED";
            case 17 -> "TLAS_BOUND";
            case 18 -> "INTERACTIVE_TARGET_CAPTURED";
            case 19 -> "INTERACTIVE_ACTIVE_READY";
            case 20 -> "INTERACTIVE_PRESENTED";
            case 21 -> "SOURCE_RECOVERY_DECISION";
            case 22 -> "MATERIAL_SLOT_INSTALLED";
            case 23 -> "INTERACTIVE_MUTATION_OBSERVED";
            case 24 -> "RESIDENCY_RETIRE_REQUESTED";
            case 25 -> "CPU_MESH_RETIRED";
            case 26 -> "NATIVE_SOURCE_RETIRED";
            case 27 -> "NATIVE_BLAS_RETIRED";
            case 28 -> "NATIVE_MATERIAL_RETIRED";
            case 29 -> "INTERACTIVE_REFRESH_DECISION";
            default -> "UNKNOWN";
        };
    }

    private record InspectedLifecycleEvent(
            long eventNanos,
            long sequence,
            int stage,
            int source,
            int outcome,
            int snapshotIdentity,
            long generation,
            long revision,
            long relatedGeneration,
            int sourceFlags,
            int queueDepth,
            long value
    ) {
    }

    private record StageKey(int stage, int source, int outcome) implements Comparable<StageKey> {
        @Override
        public int compareTo(StageKey other) {
            int result = Integer.compare(stage, other.stage);
            if (result == 0) result = Integer.compare(source, other.source);
            return result == 0 ? Integer.compare(outcome, other.outcome) : result;
        }
    }

    private record AllocationKey(String className, String origin) implements Comparable<AllocationKey> {
        @Override
        public int compareTo(AllocationKey other) {
            int result = className.compareTo(other.className);
            return result == 0 ? origin.compareTo(other.origin) : result;
        }

        @Override
        public String toString() {
            return className + " " + origin;
        }
    }

    private static final class AllocationStats {
        private long samples;
        private long weightedBytes;
        private String stack = "<no-stack>";

        private void record(long weight, RecordedEvent event) {
            if (weight < 0L) {
                throw new IllegalArgumentException("allocation sample weight must not be negative");
            }
            Objects.requireNonNull(event, "event");
            samples = Math.incrementExact(samples);
            weightedBytes = Math.addExact(weightedBytes, weight);
            if ("<no-stack>".equals(stack)) {
                stack = allocationStack(event);
            }
        }

        private String asLine() {
            return "samples=" + samples + " weightedMiB="
                    + String.format("%.3f", weightedBytes / (1024.0 * 1024.0));
        }
    }

    private static String allocationOrigin(RecordedEvent event) {
        if (event.getStackTrace() == null || event.getStackTrace().getFrames().isEmpty()) {
            return "<no-stack>";
        }
        RecordedFrame frame = event.getStackTrace().getFrames().getFirst();
        return frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
    }

    private static String allocationStack(RecordedEvent event) {
        if (event.getStackTrace() == null || event.getStackTrace().getFrames().isEmpty()) {
            return "<no-stack>";
        }
        return event.getStackTrace().getFrames().stream()
                .limit(16)
                .map(frame -> frame.getMethod().getType().getName() + "." + frame.getMethod().getName())
                .reduce((caller, callee) -> caller + " <- " + callee)
                .orElse("<no-stack>");
    }

    private record SectionKey(int x, int y, int z) implements Comparable<SectionKey> {
        @Override
        public int compareTo(SectionKey other) {
            int result = Integer.compare(x, other.x);
            if (result == 0) result = Integer.compare(y, other.y);
            return result == 0 ? Integer.compare(z, other.z) : result;
        }

        @Override
        public String toString() {
            return x + "," + y + "," + z;
        }
    }

    private record MutationRevisionKey(SectionKey key, long revision)
            implements Comparable<MutationRevisionKey> {
        @Override
        public int compareTo(MutationRevisionKey other) {
            int result = key.compareTo(other.key);
            return result == 0 ? Long.compare(revision, other.revision) : result;
        }
    }

    private static final class MutationRevisionStats {
        private long refreshDecisionNanos = Long.MAX_VALUE;
        private long ticketNanos = Long.MAX_VALUE;
        private long workCompleteNanos = Long.MAX_VALUE;
        private long blasNanos = Long.MAX_VALUE;
        private long materialSlotNanos = Long.MAX_VALUE;
        private long targetNanos = Long.MAX_VALUE;
        private long tlasBoundNanos = Long.MAX_VALUE;
        private long activeReadyNanos = Long.MAX_VALUE;
        private long presentedNanos = Long.MAX_VALUE;
        private long materialRevision = -1L;
        private int materialSlot = -1;
        private int materialFirstFace = -1;
        private int materialCapacity = -1;
        private int materialFaces = -1;
        private long materialHash = -1L;
        private long publicationGeneration = -1L;
        private long descriptorGeneration = -1L;
        private long publishedMaterialRevision = -1L;
        private long publishedSectionMaterialRevision = -1L;

        private void record(
                int stage,
                long eventNanos,
                long generation,
                long relatedGeneration,
                int queueDepth,
                long value,
                Map<Integer, MaterialSlotState> materialSlots,
                Map<Long, ScenePublicationState> scenePublications
        ) {
            if (stage == 29) refreshDecisionNanos = Math.min(refreshDecisionNanos, eventNanos);
            else if (stage == 6) ticketNanos = Math.min(ticketNanos, eventNanos);
            else if (stage == 10) workCompleteNanos = Math.min(workCompleteNanos, eventNanos);
            else if (stage == 14) blasNanos = Math.min(blasNanos, eventNanos);
            else if (stage == 22) {
                materialSlotNanos = Math.min(materialSlotNanos, eventNanos);
                materialRevision = generation;
                materialSlot = Math.toIntExact(value);
                materialFaces = queueDepth;
                materialHash = relatedGeneration;
                MaterialSlotState slotState = materialSlots.get(materialSlot);
                if (slotState != null) {
                    materialFirstFace = slotState.firstFace();
                    materialCapacity = slotState.capacity();
                }
            }
            else if (stage == 18) targetNanos = Math.min(targetNanos, eventNanos);
            else if (stage == 17) {
                tlasBoundNanos = Math.min(tlasBoundNanos, eventNanos);
                publicationGeneration = value;
                ScenePublicationState publication = scenePublications.get(publicationGeneration);
                if (publication != null) {
                    descriptorGeneration = publication.descriptorGeneration();
                    publishedMaterialRevision = publication.materialRevision();
                    publishedSectionMaterialRevision = publication.sectionMaterialRevision();
                }
            }
            else if (stage == 19) activeReadyNanos = Math.min(activeReadyNanos, eventNanos);
            else if (stage == 20) presentedNanos = Math.min(presentedNanos, eventNanos);
        }

        private long anchorNanos() {
            if (refreshDecisionNanos != Long.MAX_VALUE) return refreshDecisionNanos;
            return ticketNanos != Long.MAX_VALUE ? ticketNanos : targetNanos;
        }

        private String asLine() {
            return latencyFromRefresh(ticketNanos) + " " + latencyMillis(workCompleteNanos) + " " + latencyMillis(blasNanos) + " "
                    + latencyMillis(materialSlotNanos) + " " + latencyMillis(targetNanos) + " "
                    + latencyMillis(tlasBoundNanos) + " " + latencyMillis(activeReadyNanos) + " "
                    + latencyMillis(presentedNanos) + " " + materialRevision + " " + materialSlot + " "
                    + materialFirstFace + " " + materialCapacity + " " + materialFaces + " "
                    + Long.toUnsignedString(materialHash) + " " + publicationGeneration + " "
                    + descriptorGeneration + " " + publishedMaterialRevision + " "
                    + publishedSectionMaterialRevision + " " + firstMissingStage();
        }

        private String latencyMillis(long stageNanos) {
            long anchor = ticketNanos != Long.MAX_VALUE ? ticketNanos : anchorNanos();
            if (anchor == Long.MAX_VALUE || stageNanos == Long.MAX_VALUE || stageNanos < anchor) {
                return "-";
            }
            return String.format("%.3f", (stageNanos - anchor) / 1_000_000.0);
        }

        private String latencyFromRefresh(long stageNanos) {
            if (refreshDecisionNanos == Long.MAX_VALUE || stageNanos == Long.MAX_VALUE
                    || stageNanos < refreshDecisionNanos) {
                return "-";
            }
            return String.format("%.3f", (stageNanos - refreshDecisionNanos) / 1_000_000.0);
        }

        private String firstMissingStage() {
            if (refreshDecisionNanos == Long.MAX_VALUE) return "REFRESH_DECISION";
            if (ticketNanos == Long.MAX_VALUE) return "CPU_TICKET";
            if (workCompleteNanos == Long.MAX_VALUE) return "CPU_WORK_COMPLETE";
            if (blasNanos == Long.MAX_VALUE) return "BLAS_ENQUEUE";
            if (materialSlotNanos == Long.MAX_VALUE) return "MATERIAL_SLOT";
            if (targetNanos == Long.MAX_VALUE) return "TARGET_CAPTURED";
            if (tlasBoundNanos == Long.MAX_VALUE) return "TLAS_BOUND";
            if (activeReadyNanos == Long.MAX_VALUE) return "ACTIVE_READY";
            if (presentedNanos == Long.MAX_VALUE) return "PRESENTED";
            return "NONE";
        }
    }

    private record MaterialSlotState(
            int firstFace,
            int capacity,
            int requiredFaces,
            String stage,
            String rangeDecision
    ) {
    }

    private record ScenePublicationState(
            long descriptorGeneration,
            long worldTlasRevision,
            long materialRevision,
            long sectionMaterialRevision,
            int reason
    ) {
    }

    private static final class StageStats {
        private long events;
        private int maxQueue;
        private final Map<SectionKey, Boolean> keys = new HashMap<>();
        private final Map<Integer, Boolean> snapshotIdentities = new HashMap<>();

        private void record(SectionKey key, int identity, int queueDepth) {
            events++;
            maxQueue = Math.max(maxQueue, queueDepth);
            keys.put(key, Boolean.TRUE);
            if (identity != 0) snapshotIdentities.put(identity, Boolean.TRUE);
        }
    }

    private static final class OracleStats {
        private static final OracleStats EMPTY = new OracleStats();
        private long events;
        private int maxVanillaQuads;
        private int maxRtQuads;
        private final Map<SectionKey, Boolean> keys = new HashMap<>();
        private final Map<String, Long> fields = new HashMap<>();

        private void record(SectionKey key, int vanillaQuads, int rtQuads, String field) {
            events++;
            maxVanillaQuads = Math.max(maxVanillaQuads, vanillaQuads);
            maxRtQuads = Math.max(maxRtQuads, rtQuads);
            keys.put(key, Boolean.TRUE);
            if (field != null && !field.isBlank()) {
                fields.merge(field, 1L, Long::sum);
            }
        }

        private String asLine() {
            String fieldsLine = fields.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(4)
                    .map(entry -> entry.getKey() + ':' + entry.getValue())
                    .reduce((left, right) -> left + ',' + right)
                    .orElse("-");
            return events + " " + keys.size() + " " + maxVanillaQuads + " " + maxRtQuads + " " + fieldsLine;
        }
    }

    private static final class OracleSectionStats {
        private long events;
        private long mismatches;
        private final Map<String, Long> fields = new HashMap<>();
        private final Map<Long, Boolean> revisions = new HashMap<>();

        private void record(String outcome, String field, long revision) {
            events++;
            if ("geometryMismatch".equals(outcome)) {
                mismatches++;
            }
            if (revision >= 0L) {
                revisions.put(revision, Boolean.TRUE);
            }
            if (field != null && !field.isBlank()) {
                fields.merge(field, 1L, Long::sum);
            }
        }
    }

    private static final class SectionStats {
        private int sourceCapture;
        private int tickets;
        private int supersedes;
        private int workStarts;
        private int workCompletes;
        private int workSuperseded;
        private int commits;
        private int staleCommits;
        private int blas;
        private int directTickets;
        private int neighborOnlyTickets;
        private int materialOnlyTickets;
        private int residencyRetireRequests;
        private int cpuMeshRetirements;
        private int nativeSourceRetirements;
        private int nativeBlasRetirements;
        private int nativeMaterialRetirements;
        private int captureSourceMask;
        private final Map<Integer, Boolean> snapshotIdentities = new HashMap<>();
        private final Map<Long, Boolean> revisions = new HashMap<>();

        private void record(
                int stage,
                int source,
                int identity,
                long generation,
                long revision,
                int sourceFlags
        ) {
            if (stage == 1) {
                sourceCapture++;
                if (source > 0 && source < Integer.SIZE) captureSourceMask |= 1 << source;
            }
            else if (stage == 6) {
                tickets++;
                if ((sourceFlags & 128) != 0) directTickets++;
                if ((sourceFlags & 64) != 0 && (sourceFlags & 128) == 0) neighborOnlyTickets++;
                if ((sourceFlags & 32) != 0) materialOnlyTickets++;
            }
            else if (stage == 8) supersedes++;
            else if (stage == 9) workStarts++;
            else if (stage == 10) workCompletes++;
            else if (stage == 11) workSuperseded++;
            else if (stage == 12) commits++;
            else if (stage == 13) staleCommits++;
            else if (stage == 14) blas++;
            else if (stage == 24) residencyRetireRequests++;
            else if (stage == 25) cpuMeshRetirements++;
            else if (stage == 26) nativeSourceRetirements++;
            else if (stage == 27) nativeBlasRetirements++;
            else if (stage == 28) nativeMaterialRetirements++;
            if (identity != 0) snapshotIdentities.put(identity, Boolean.TRUE);
            if (revision >= 0L) revisions.put(revision, Boolean.TRUE);
        }

        private int repeatScore() {
            return sourceCapture + tickets + supersedes * 4 + workStarts + workSuperseded * 4
                    + staleCommits * 4 + blas;
        }

        private String asLine() {
            return sourceCapture + " " + tickets + " " + supersedes + " " + workStarts + " "
                    + workCompletes + " " + workSuperseded + " " + commits + " " + staleCommits + " "
                    + blas + " " + snapshotIdentities.size() + " " + revisions.size();
        }

        private int retirementCompletenessScore() {
            int score = 0;
            if (cpuMeshRetirements > 0) score++;
            if (nativeSourceRetirements > 0) score++;
            if (nativeBlasRetirements > 0) score++;
            if (nativeMaterialRetirements > 0) score++;
            return score;
        }

        private String retirementLine() {
            return residencyRetireRequests + " " + cpuMeshRetirements + " "
                    + nativeSourceRetirements + " " + nativeBlasRetirements + " "
                    + nativeMaterialRetirements + " " + firstUnaccountedRetirementOwner();
        }

        private String firstUnaccountedRetirementOwner() {
            if (cpuMeshRetirements == 0) return "CPU_MESH";
            if (nativeSourceRetirements == 0) return "NATIVE_SOURCE";
            if (nativeBlasRetirements == 0) return "NATIVE_BLAS";
            if (nativeMaterialRetirements == 0) return "MATERIAL";
            return "NONE";
        }
    }

    /**
     * A section may have no mesh or BLAS at retirement time, but every owner must still emit its
     * accounted decision.  This summary distinguishes a legitimately absent resource from a missing
     * downstream lifecycle transition.
     */
    private static final class ResidencyRetirementSummary {
        private long requested;
        private long cpuMesh;
        private long nativeSource;
        private long nativeBlas;
        private long material;
        private long complete;

        private void record(SectionStats section) {
            if (section.residencyRetireRequests == 0) {
                return;
            }
            requested++;
            if (section.cpuMeshRetirements > 0) cpuMesh++;
            if (section.nativeSourceRetirements > 0) nativeSource++;
            if (section.nativeBlasRetirements > 0) nativeBlas++;
            if (section.nativeMaterialRetirements > 0) material++;
            if ("NONE".equals(section.firstUnaccountedRetirementOwner())) complete++;
        }

        private String asLine() {
            return "residency retirement closure: requested=" + requested
                    + ", cpuMesh=" + cpuMesh
                    + ", nativeSource=" + nativeSource
                    + ", nativeBlas=" + nativeBlas
                    + ", material=" + material
                    + ", complete=" + complete;
        }
    }

    private static final class SnapshotStats {
        private final SectionKey key;
        private int sourceMask;
        private int tickets;
        private int blas;

        private SnapshotStats(SectionKey key) {
            this.key = key;
        }

        private void record(int stage, int source, long generation, long revision) {
            if (source > 0 && source < Integer.SIZE) sourceMask |= 1 << source;
            if (stage == 6) tickets++;
            if (stage == 14) blas++;
        }

        private boolean hasMultipleSources() {
            return Integer.bitCount(sourceMask) > 1;
        }
    }

    /**
     * Section-BLAS lifecycle records are emitted once per section, while queue
     * ownership is per build sequence.  Deduplicating here measures the actual
     * scheduler page size instead of inflating it by the page's member count.
     */
    private static final class BlasSubmissionStats {
        private final Set<Long> sequences = new HashSet<>();
        private final ArrayList<Long> submissionNanos = new ArrayList<>();
        private long submittedBatches;
        private long submittedSections;
        private long interactiveSections;
        private long preferredSections;
        private long batchesWithInteractiveSections;
        private long batchesWithPreferredSections;
        private long gpuBatchesAheadTotal;
        private long recordingElapsedNanos;
        private long maxRecordingElapsedNanos;
        private long recordingElapsedSamples;
        private final Set<Long> completedSequences = new HashSet<>();
        private long gpuCompletionElapsedNanos;
        private long maxGpuCompletionElapsedNanos;
        private long gpuExecutionNanos;
        private long maxGpuExecutionNanos;
        private long gpuExecutionSamples;
        private long lastNotReadyToObservationNanos;
        private long maxLastNotReadyToObservationNanos;
        private long fenceNotReadyPolls;
        private int minSections = Integer.MAX_VALUE;
        private int maxSections;
        private int maxGpuBatchesAhead;
        private int maxGpuSubmissionWindow;

        private void record(
                long sequence,
                int batchSections,
                int batchInteractiveSections,
                int batchPreferredSections,
                int gpuBatchesAhead,
                int gpuSubmissionWindow,
                long submissionNanos,
                long elapsedNanos
        ) {
            if (!sequences.add(sequence)) {
                return;
            }
            if (batchSections <= 0 || batchInteractiveSections < 0 || batchPreferredSections < 0
                    || gpuBatchesAhead < 0 || gpuSubmissionWindow <= 0) {
                throw new IllegalStateException("invalid BLAS submission evidence");
            }
            if (submissionNanos < 0L || elapsedNanos < -1L) {
                throw new IllegalStateException("invalid BLAS submission timing evidence");
            }
            submittedBatches++;
            submittedSections += batchSections;
            interactiveSections += batchInteractiveSections;
            preferredSections += batchPreferredSections;
            if (batchInteractiveSections > 0) batchesWithInteractiveSections++;
            if (batchPreferredSections > 0) batchesWithPreferredSections++;
            gpuBatchesAheadTotal += gpuBatchesAhead;
            if (elapsedNanos >= 0L) {
                recordingElapsedNanos += elapsedNanos;
                maxRecordingElapsedNanos = Math.max(maxRecordingElapsedNanos, elapsedNanos);
                recordingElapsedSamples++;
            }
            this.submissionNanos.add(submissionNanos);
            minSections = Math.min(minSections, batchSections);
            maxSections = Math.max(maxSections, batchSections);
            maxGpuBatchesAhead = Math.max(maxGpuBatchesAhead, gpuBatchesAhead);
            maxGpuSubmissionWindow = Math.max(maxGpuSubmissionWindow, gpuSubmissionWindow);
        }

        private String asLine() {
            if (submittedBatches == 0L) {
                return "blas submission batches=0";
            }
            submissionNanos.sort(Long::compare);
            long totalGapNanos = 0L;
            long maxGapNanos = 0L;
            for (int index = 1; index < submissionNanos.size(); index++) {
                long gap = submissionNanos.get(index) - submissionNanos.get(index - 1);
                totalGapNanos += gap;
                maxGapNanos = Math.max(maxGapNanos, gap);
            }
            long intervalCount = Math.max(1L, submittedBatches - 1L);
            return "blas submission batches=" + submittedBatches
                    + ", sections={total=" + submittedSections
                    + ", min=" + minSections
                    + ", avg=" + String.format("%.2f", submittedSections / (double) submittedBatches)
                    + ", max=" + maxSections + '}'
                    + ", interactiveSections=" + interactiveSections
                    + ", preferredSections=" + preferredSections
                    + ", batchesWithInteractive=" + batchesWithInteractiveSections
                    + ", batchesWithPreferred=" + batchesWithPreferredSections
                    + ", gpuAhead={avg=" + String.format("%.2f", gpuBatchesAheadTotal / (double) submittedBatches)
                    + ", max=" + maxGpuBatchesAhead
                    + ", window=" + maxGpuSubmissionWindow + '}'
                    + ", timingMs={recordSamples=" + recordingElapsedSamples + '/' + submittedBatches
                    + ", recordAvg=" + String.format("%.3f", recordingElapsedSamples == 0L
                    ? 0.0 : recordingElapsedNanos / (double) recordingElapsedSamples / 1_000_000.0)
                    + ", recordMax=" + String.format("%.3f", maxRecordingElapsedNanos / 1_000_000.0)
                    + ", submitGapAvg=" + String.format("%.3f", totalGapNanos / (double) intervalCount / 1_000_000.0)
                    + ", submitGapMax=" + String.format("%.3f", maxGapNanos / 1_000_000.0)
                    + ", gpuCompleteSamples=" + completedSequences.size() + '/' + submittedBatches
                    + ", gpuCompleteAvg=" + String.format("%.3f", completedSequences.isEmpty()
                    ? 0.0 : gpuCompletionElapsedNanos / (double) completedSequences.size() / 1_000_000.0)
                    + ", gpuCompleteMax=" + String.format("%.3f", maxGpuCompletionElapsedNanos / 1_000_000.0)
                    + ", gpuExecutionSamples=" + gpuExecutionSamples + '/' + completedSequences.size()
                    + ", gpuExecutionAvg=" + String.format("%.3f", gpuExecutionSamples == 0L
                    ? 0.0 : gpuExecutionNanos / (double) gpuExecutionSamples / 1_000_000.0)
                    + ", gpuExecutionMax=" + String.format("%.3f", maxGpuExecutionNanos / 1_000_000.0)
                    + ", lastPollToCompleteAvg=" + String.format("%.3f", completedSequences.isEmpty()
                    ? 0.0 : lastNotReadyToObservationNanos / (double) completedSequences.size() / 1_000_000.0)
                    + ", lastPollToCompleteMax=" + String.format("%.3f", maxLastNotReadyToObservationNanos / 1_000_000.0)
                    + ", notReadyPolls=" + fenceNotReadyPolls
                    + '}';
        }

        private void recordGpuCompletion(
                long sequence,
                long elapsedNanos,
                long executionNanos,
                long lastPollToCompleteNanos,
                long notReadyPolls
        ) {
            if (sequence < 0L || elapsedNanos < 0L || executionNanos < -1L
                    || lastPollToCompleteNanos < 0L || notReadyPolls < 0L) {
                throw new IllegalStateException("invalid BLAS GPU completion evidence");
            }
            if (!completedSequences.add(sequence)) {
                return;
            }
            gpuCompletionElapsedNanos = Math.addExact(gpuCompletionElapsedNanos, elapsedNanos);
            maxGpuCompletionElapsedNanos = Math.max(maxGpuCompletionElapsedNanos, elapsedNanos);
            if (executionNanos >= 0L) {
                gpuExecutionNanos = Math.addExact(gpuExecutionNanos, executionNanos);
                maxGpuExecutionNanos = Math.max(maxGpuExecutionNanos, executionNanos);
                gpuExecutionSamples++;
            }
            lastNotReadyToObservationNanos = Math.addExact(
                    lastNotReadyToObservationNanos,
                    lastPollToCompleteNanos
            );
            maxLastNotReadyToObservationNanos = Math.max(
                    maxLastNotReadyToObservationNanos,
                    lastPollToCompleteNanos
            );
            fenceNotReadyPolls = Math.addExact(fenceNotReadyPolls, notReadyPolls);
        }
    }

    /** Separates a missing scheduler pump from an explicit admission decision. */
    private static final class SchedulerStats {
        private final Map<String, Long> outcomes = new LinkedHashMap<>();
        private long events;
        private long firstNanos = Long.MAX_VALUE;
        private long lastNanos = Long.MIN_VALUE;
        private long maxGapNanos;
        private long previousNanos = Long.MIN_VALUE;
        private int maxPendingBuilds;
        private int maxRecordingBatches;
        private int maxGpuBatches;
        private int maxIncompleteGpuBatches;

        private void record(RecordedEvent event) {
            String outcome = event.getString("outcome");
            long timestamp = eventNanos(event);
            events++;
            outcomes.merge(outcome, 1L, Long::sum);
            firstNanos = Math.min(firstNanos, timestamp);
            lastNanos = Math.max(lastNanos, timestamp);
            if (previousNanos != Long.MIN_VALUE) {
                maxGapNanos = Math.max(maxGapNanos, timestamp - previousNanos);
            }
            previousNanos = timestamp;
            maxPendingBuilds = Math.max(maxPendingBuilds, event.getInt("pendingBuilds"));
            maxRecordingBatches = Math.max(maxRecordingBatches, event.getInt("recordingBatches"));
            maxGpuBatches = Math.max(maxGpuBatches, event.getInt("gpuBatches"));
            maxIncompleteGpuBatches = Math.max(maxIncompleteGpuBatches, event.getInt("incompleteGpuBatches"));
        }

        private String asLine() {
            if (events == 0L) {
                return "blas scheduler events=0";
            }
            return "blas scheduler events=" + events
                    + ", spanMs=" + (lastNanos - firstNanos) / 1_000_000L
                    + ", maxEventGapMs=" + maxGapNanos / 1_000_000L
                    + ", peaks={pending=" + maxPendingBuilds
                    + ", recordings=" + maxRecordingBatches
                    + ", gpu=" + maxGpuBatches
                    + ", incompleteGpu=" + maxIncompleteGpuBatches + '}'
                    + ", outcomes=" + outcomes;
        }
    }

    /** Reports real renderer-owned stalls separately from shader/presentation frame time. */
    private static final class StallStats {
        private static final String[] PHASE_FIELDS = {
                "ingestMicros", "preBuildMicros", "sectionCompletionPumpMicros",
                "buildBudgetMicros", "buildSectionMicros", "postBuildMicros",
                "worldTlasMicros", "worldTlasSchedulerMicros", "worldTlasBindMicros", "dispatchMicros"
        };
        private final Map<String, Long> terminalStages = new LinkedHashMap<>();
        private final long[] phaseTotals = new long[PHASE_FIELDS.length];
        private final long[] phaseMaxima = new long[PHASE_FIELDS.length];
        private long events;
        private long maxTotalMicros;
        private long maxPendingSections;
        private long maxPendingFrameAgeMillis;

        private void record(RecordedEvent event) {
            events++;
            terminalStages.merge(event.getString("terminalStage"), 1L, Long::sum);
            maxTotalMicros = Math.max(maxTotalMicros, event.getLong("totalMicros"));
            maxPendingSections = Math.max(maxPendingSections, event.getLong("pendingRtSections"));
            maxPendingFrameAgeMillis = Math.max(maxPendingFrameAgeMillis, event.getLong("pendingFrameAgeMillis"));
            for (int index = 0; index < PHASE_FIELDS.length; index++) {
                long value = event.getLong(PHASE_FIELDS[index]);
                phaseTotals[index] += value;
                phaseMaxima[index] = Math.max(phaseMaxima[index], value);
            }
        }

        private String asLine() {
            StringBuilder line = new StringBuilder("accept-frame stalls=")
                    .append(events)
                    .append(", maxTotalMs=").append(String.format("%.3f", maxTotalMicros / 1_000.0))
                    .append(", maxPendingSections=").append(maxPendingSections)
                    .append(", maxPendingFrameAgeMs=").append(maxPendingFrameAgeMillis)
                    .append(", terminalStages=").append(terminalStages);
            if (events > 0L) {
                line.append(", phases={");
                for (int index = 0; index < PHASE_FIELDS.length; index++) {
                    if (index > 0) line.append(',');
                    line.append(PHASE_FIELDS[index], 0, PHASE_FIELDS[index].length() - "Micros".length())
                            .append("Ms=")
                            .append(String.format("%.3f/%.3f",
                                    phaseTotals[index] / (events * 1_000.0),
                                    phaseMaxima[index] / 1_000.0));
                }
                line.append('}');
            }
            return line.toString();
        }
    }

    /** Pinpoints which ownership operation turns a completed GPU BLAS batch into a CPU stall. */
    private static final class SectionBlasApplyPhaseStats {
        private static final String[] FIELDS = {
                "totalNanos", "prepareNanos", "residentInstallNanos", "activePublicationNanos",
                "materialSlotNanos", "bookkeepingNanos", "sourceReleaseNanos",
                "sourceTrimNanos", "residentEvictionNanos"
        };
        private final long[] totals = new long[FIELDS.length];
        private final long[] maxima = new long[FIELDS.length];
        private long events;
        private long replacements;
        private long triangles;

        private void record(RecordedEvent event) {
            events++;
            if (event.getBoolean("replacement")) replacements++;
            triangles += event.getInt("triangles");
            recordNanos(event, FIELDS, totals, maxima);
        }

        private String asLine() {
            if (events == 0L) return "section BLAS apply phases=none";
            return "section BLAS apply phases={events=" + events
                    + ", replacements=" + replacements
                    + ", trianglesAvg=" + (triangles / events)
                    + ", " + phaseLine(FIELDS, totals, maxima, events) + '}';
        }
    }

    /** Separates scheduler bookkeeping from TLAS input materialization and Vulkan submission. */
    private static final class WorldTlasSchedulerPhaseStats {
        private static final String[] FIELDS = {
                "totalNanos", "smokeAggregateNanos", "statsSnapshotNanos", "observationNanos",
                "completionPollNanos", "gateNanos", "inputSnapshotNanos", "submitNanos",
                "readinessPublishNanos"
        };
        private final long[] totals = new long[FIELDS.length];
        private final long[] maxima = new long[FIELDS.length];
        private final Map<String, Long> outcomes = new LinkedHashMap<>();
        private final Map<EmptyTransitionState, Long> emptyTransitionStates = new HashMap<>();
        private long events;
        private int maxObservedInstances;
        private int maxPendingSectionBuilds;

        private void record(RecordedEvent event) {
            events++;
            outcomes.merge(event.getString("outcome"), 1L, Long::sum);
            maxObservedInstances = Math.max(maxObservedInstances, event.getInt("observedInstances"));
            maxPendingSectionBuilds = Math.max(
                    maxPendingSectionBuilds,
                    event.getInt("pendingSectionBuilds")
            );
            if ("transitionedToEmpty".equals(event.getString("outcome"))) {
                EmptyTransitionState state = new EmptyTransitionState(
                        event.getInt("sectionActiveViewSections"),
                        event.getInt("sectionExactInstances"),
                        event.getInt("sectionFarFieldInstances"),
                        event.getInt("dynamicInstances"),
                        event.getBoolean("sectionViewAuthoritative"),
                        event.getBoolean("sectionForegroundAuthoritative")
                );
                emptyTransitionStates.merge(state, 1L, Long::sum);
            }
            recordNanos(event, FIELDS, totals, maxima);
        }

        private String asLine() {
            if (events == 0L) return "world TLAS scheduler phases=none";
            return "world TLAS scheduler phases={events=" + events
                    + ", maxObservedInstances=" + maxObservedInstances
                    + ", maxPendingSections=" + maxPendingSectionBuilds
                    + ", outcomes=" + outcomes
                    + ", emptyTransitions=" + formatEmptyTransitions()
                    + ", " + phaseLine(FIELDS, totals, maxima, events) + '}';
        }

        private String formatEmptyTransitions() {
            if (emptyTransitionStates.isEmpty()) {
                return "none";
            }
            StringBuilder result = new StringBuilder("{");
            emptyTransitionStates.entrySet().stream()
                    .sorted(Map.Entry.<EmptyTransitionState, Long>comparingByValue().reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .limit(8)
                    .forEach(entry -> {
                        if (result.length() > 1) {
                            result.append(';');
                        }
                        result.append(entry.getValue()).append('x').append(entry.getKey());
                    });
            if (emptyTransitionStates.size() > 8) {
                result.append(";other=").append(emptyTransitionStates.size() - 8);
            }
            return result.append('}').toString();
        }
    }

    /** Exact instance-lane state at the only branch allowed to clear a live world TLAS. */
    private record EmptyTransitionState(
            int activeViewSections,
            int exactInstances,
            int farFieldInstances,
            int dynamicInstances,
            boolean authoritativeView,
            boolean authoritativeForeground
    ) implements Comparable<EmptyTransitionState> {
        @Override
        public int compareTo(EmptyTransitionState other) {
            int comparison = Integer.compare(activeViewSections, other.activeViewSections);
            if (comparison != 0) return comparison;
            comparison = Integer.compare(exactInstances, other.exactInstances);
            if (comparison != 0) return comparison;
            comparison = Integer.compare(farFieldInstances, other.farFieldInstances);
            if (comparison != 0) return comparison;
            comparison = Integer.compare(dynamicInstances, other.dynamicInstances);
            if (comparison != 0) return comparison;
            comparison = Boolean.compare(authoritativeView, other.authoritativeView);
            if (comparison != 0) return comparison;
            return Boolean.compare(authoritativeForeground, other.authoritativeForeground);
        }

        @Override
        public String toString() {
            return "view=" + activeViewSections
                    + ",exact=" + exactInstances
                    + ",far=" + farFieldInstances
                    + ",dynamic=" + dynamicInstances
                    + ",authoritativeView=" + authoritativeView
                    + ",authoritativeForeground=" + authoritativeForeground;
        }
    }

    private static void recordNanos(
            RecordedEvent event,
            String[] fields,
            long[] totals,
            long[] maxima
    ) {
        for (int index = 0; index < fields.length; index++) {
            long value = event.getLong(fields[index]);
            totals[index] = Math.addExact(totals[index], value);
            maxima[index] = Math.max(maxima[index], value);
        }
    }

    private static String phaseLine(String[] fields, long[] totals, long[] maxima, long events) {
        StringBuilder line = new StringBuilder("phasesMs={");
        for (int index = 0; index < fields.length; index++) {
            if (index > 0) line.append(',');
            String field = fields[index];
            line.append(field, 0, field.length() - "Nanos".length())
                    .append('=')
                    .append(String.format("%.3f/%.3f",
                            totals[index] / (events * 1_000_000.0),
                            maxima[index] / 1_000_000.0));
        }
        return line.append('}').toString();
    }

    /** Aggregates frame-level source admission evidence without losing pressure peaks. */
    private static final class SourceAdmissionPressureStats {
        private long events;
        private long totalMissingSources;
        private long totalForegroundSlots;
        private long totalRecoverySlots;
        private long totalRefreshSlots;
        private long ordinaryRefreshPendingFrames;
        private int maxTargetSections;
        private int maxPendingMutations;
        private int maxMissingSources;
        private int maxPendingSceneSections;
        private int maxPendingCpuBuilds;
        private int maxCompletedCpuBuildsWaiting;
        private int maxKnownRenderableMeshSections;
        private long maxTotalEvictedMeshSections;

        private void record(RecordedEvent event) {
            events++;
            int missingSources = event.getInt("missingSources");
            int foregroundSlots = event.getInt("foregroundSlots");
            int recoverySlots = event.getInt("recoverySlots");
            int refreshSlots = event.getInt("refreshSlots");
            totalMissingSources += missingSources;
            totalForegroundSlots += foregroundSlots;
            totalRecoverySlots += recoverySlots;
            totalRefreshSlots += refreshSlots;
            if (event.getBoolean("ordinaryRefreshPending")) ordinaryRefreshPendingFrames++;
            maxTargetSections = Math.max(maxTargetSections, event.getInt("targetSections"));
            maxPendingMutations = Math.max(maxPendingMutations, event.getInt("pendingMutations"));
            maxMissingSources = Math.max(maxMissingSources, missingSources);
            maxPendingSceneSections = Math.max(maxPendingSceneSections, event.getInt("pendingSceneSections"));
            maxPendingCpuBuilds = Math.max(maxPendingCpuBuilds, event.getInt("pendingCpuBuilds"));
            maxCompletedCpuBuildsWaiting = Math.max(
                    maxCompletedCpuBuildsWaiting,
                    event.getInt("completedCpuBuildsWaiting")
            );
            maxKnownRenderableMeshSections = Math.max(
                    maxKnownRenderableMeshSections,
                    event.getInt("knownRenderableMeshSections")
            );
            maxTotalEvictedMeshSections = Math.max(
                    maxTotalEvictedMeshSections,
                    event.getLong("totalEvictedMeshSections")
            );
        }

        private String asLine() {
            if (events == 0L) {
                return "source admission pressure events=0";
            }
            return "source admission pressure events=" + events
                    + ", averages={missing=" + String.format("%.2f", totalMissingSources / (double) events)
                    + ", foregroundSlots=" + String.format("%.2f", totalForegroundSlots / (double) events)
                    + ", recoverySlots=" + String.format("%.2f", totalRecoverySlots / (double) events)
                    + ", refreshSlots=" + String.format("%.2f", totalRefreshSlots / (double) events) + '}'
                    + ", ordinaryRefreshPendingFrames=" + ordinaryRefreshPendingFrames
                    + ", peaks={target=" + maxTargetSections
                    + ", pendingMutations=" + maxPendingMutations
                    + ", missing=" + maxMissingSources
                    + ", pendingScene=" + maxPendingSceneSections
                    + ", pendingCpu=" + maxPendingCpuBuilds
                    + ", completedCpuWaiting=" + maxCompletedCpuBuildsWaiting
                    + ", renderable=" + maxKnownRenderableMeshSections
                    + ", evictedMesh=" + maxTotalEvictedMeshSections + '}';
        }
    }

    private static long eventNanos(RecordedEvent event) {
        var timestamp = event.getStartTime();
        return Math.addExact(
                Math.multiplyExact(timestamp.getEpochSecond(), 1_000_000_000L),
                timestamp.getNano()
        );
    }

    private static final class FrameEndRtCoreStats {
        private long events;
        private long totalMicros;
        private long publishMicros;
        private long observeMicros;
        private long smokeMicros;
        private long maxTotalMicros;

        private void record(long totalMicros, long publishMicros, long observeMicros, long smokeMicros) {
            events++;
            this.totalMicros += totalMicros;
            this.publishMicros += publishMicros;
            this.observeMicros += observeMicros;
            this.smokeMicros += smokeMicros;
            maxTotalMicros = Math.max(maxTotalMicros, totalMicros);
        }

        private String asLine() {
            if (events == 0L) return "frame-end RT stalls=none";
            return "frame-end RT stalls={events=" + events
                    + ", totalMs={avg=" + micros(totalMicros / events) + ",max=" + micros(maxTotalMicros) + '}'
                    + ", publishMsAvg=" + micros(publishMicros / events)
                    + ", observeMsAvg=" + micros(observeMicros / events)
                    + ", smokeMsAvg=" + micros(smokeMicros / events) + '}';
        }

        private static String micros(long micros) {
            return String.format("%.3f", micros / 1_000.0);
        }
    }

    private static final class RendererFrameEndStallStats {
        private static final String[] FIELDS = {
                "telemetryMicros", "capabilityMicros", "drainMicros", "submitMicros",
                "rememberMicros", "logGateMicros", "backfillMicros", "diagnosticsMicros"
        };
        private long events;
        private long maxTotalMicros;
        private final long[] totals = new long[FIELDS.length];
        private final long[] maxima = new long[FIELDS.length];

        private void record(RecordedEvent event) {
            events++;
            maxTotalMicros = Math.max(maxTotalMicros, event.getLong("totalMicros"));
            for (int index = 0; index < FIELDS.length; index++) {
                long value = event.getLong(FIELDS[index]);
                totals[index] += value;
                maxima[index] = Math.max(maxima[index], value);
            }
        }

        private String asLine() {
            if (events == 0L) return "renderer frame-end stages=none";
            StringBuilder line = new StringBuilder("renderer frame-end stages={events=")
                    .append(events).append(", maxTotalMs=").append(micros(maxTotalMicros));
            for (int index = 0; index < FIELDS.length; index++) {
                line.append(", ").append(FIELDS[index], 0, FIELDS[index].length() - "Micros".length())
                        .append("Ms={avg=").append(micros(totals[index] / events))
                        .append(",max=").append(micros(maxima[index])).append('}');
            }
            return line.append('}').toString();
        }

        private static String micros(long micros) {
            return String.format("%.3f", micros / 1_000.0);
        }
    }

    private static final class GarbageCollectionStats {
        private long events;
        private long totalNanos;
        private long maxNanos;
        private final Map<String, Long> byName = new HashMap<>();

        private void record(String name, long pauseNanos, long longestPauseNanos) {
            events++;
            totalNanos += pauseNanos;
            maxNanos = Math.max(maxNanos, longestPauseNanos);
            byName.merge(name == null ? "unknown" : name, 1L, Long::sum);
        }

        private String asLine() {
            if (events == 0L) return "GC pauses=none";
            String kinds = byName.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .map(entry -> entry.getKey() + ':' + entry.getValue())
                    .reduce((left, right) -> left + ',' + right)
                    .orElse("-");
            return "GC pauses={events=" + events + ", totalMs=" + millis(totalNanos)
                    + ", maxMs=" + millis(maxNanos) + ", kinds=" + kinds + '}';
        }

        private static String millis(long nanos) {
            return String.format("%.3f", nanos / 1_000_000.0);
        }
    }

    private static final class MesherPhaseStats {
        private long events;
        private long classificationNanos;
        private long classificationCpuNanos;
        private long surfaceEmissionNanos;
        private long surfaceEmissionCpuNanos;
        private long totalNanos;
        private long faces;
        private long blockSources;
        private long fluidSources;
        private long maxClassificationNanos;
        private long maxSurfaceEmissionNanos;
        private long maxTotalNanos;

        private void record(
                long classificationNanos,
                long classificationCpuNanos,
                long surfaceEmissionNanos,
                long surfaceEmissionCpuNanos,
                long totalNanos,
                int faces,
                int blockSources,
                int fluidSources
        ) {
            events++;
            this.classificationNanos += classificationNanos;
            this.classificationCpuNanos += classificationCpuNanos;
            this.surfaceEmissionNanos += surfaceEmissionNanos;
            this.surfaceEmissionCpuNanos += surfaceEmissionCpuNanos;
            this.totalNanos += totalNanos;
            this.faces += faces;
            this.blockSources += blockSources;
            this.fluidSources += fluidSources;
            maxClassificationNanos = Math.max(maxClassificationNanos, classificationNanos);
            maxSurfaceEmissionNanos = Math.max(maxSurfaceEmissionNanos, surfaceEmissionNanos);
            maxTotalNanos = Math.max(maxTotalNanos, totalNanos);
        }

        private String asLine() {
            if (events == 0L) {
                return "mesher phases=none";
            }
            return "mesher phases={classificationMs={avg=" + millis(classificationNanos / events)
                    + ",cpuAvg=" + millis(classificationCpuNanos / events)
                    + ",max=" + millis(maxClassificationNanos) + '}'
                    + ", emissionMs={avg=" + millis(surfaceEmissionNanos / events)
                    + ",cpuAvg=" + millis(surfaceEmissionCpuNanos / events)
                    + ",max=" + millis(maxSurfaceEmissionNanos) + '}'
                    + ", totalMs={avg=" + millis(totalNanos / events)
                    + ",max=" + millis(maxTotalNanos) + '}'
                    + ", inputs={facesAvg=" + (faces / events)
                    + ",blocksAvg=" + (blockSources / events)
                    + ",fluidsAvg=" + (fluidSources / events) + "}}";
        }

        private static String millis(long nanos) {
            return String.format("%.3f", nanos / 1_000_000.0);
        }
    }

    /** Quantifies whether one host mutation leaked urgency into unrelated section generations. */
    private static final class MutationFlagStats {
        private static final int BLOCK_MUTATION_FLAG = 1 << 1;
        private static final int BLAS_ENQUEUE_STAGE = 14;

        private long events;
        private final Set<SectionKey> keys = new HashSet<>();
        private final Set<MutationRevisionKey> revisions = new HashSet<>();
        private final Map<Integer, Long> eventsByStage = new HashMap<>();
        private final Map<SectionKey, Long> blasEnqueuesByKey = new HashMap<>();
        private int minX = Integer.MAX_VALUE;
        private int maxX = Integer.MIN_VALUE;
        private int minY = Integer.MAX_VALUE;
        private int maxY = Integer.MIN_VALUE;
        private int minZ = Integer.MAX_VALUE;
        private int maxZ = Integer.MIN_VALUE;

        private void record(int stage, SectionKey key, long revision, int sourceFlags) {
            if ((sourceFlags & BLOCK_MUTATION_FLAG) == 0) {
                return;
            }
            events++;
            keys.add(key);
            minX = Math.min(minX, key.x());
            maxX = Math.max(maxX, key.x());
            minY = Math.min(minY, key.y());
            maxY = Math.max(maxY, key.y());
            minZ = Math.min(minZ, key.z());
            maxZ = Math.max(maxZ, key.z());
            if (revision >= 0L) {
                revisions.add(new MutationRevisionKey(key, revision));
            }
            eventsByStage.merge(stage, 1L, Long::sum);
            if (stage == BLAS_ENQUEUE_STAGE) {
                blasEnqueuesByKey.merge(key, 1L, Long::sum);
            }
        }

        private String asLine() {
            long repeatedBlasKeys = blasEnqueuesByKey.values().stream().filter(count -> count > 1L).count();
            long maxBlasEnqueuesPerKey = blasEnqueuesByKey.values().stream()
                    .mapToLong(Long::longValue)
                    .max()
                    .orElse(0L);
            String stages = eventsByStage.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> entry.getKey() + ":" + entry.getValue())
                    .reduce((left, right) -> left + ',' + right)
                    .orElse("-");
            return "block-mutation flags={events=" + events
                    + ", uniqueKeys=" + keys.size()
                    + ", uniqueRevisions=" + revisions.size()
                    + ", blasEnqueues=" + blasEnqueuesByKey.values().stream().mapToLong(Long::longValue).sum()
                    + ", blasKeys=" + blasEnqueuesByKey.size()
                    + ", repeatedBlasKeys=" + repeatedBlasKeys
                    + ", maxBlasEnqueuesPerKey=" + maxBlasEnqueuesPerKey
                    + ", bounds=" + (keys.isEmpty()
                    ? "empty"
                    : '[' + Integer.toString(minX) + ".." + maxX
                            + ',' + minY + ".." + maxY
                            + ',' + minZ + ".." + maxZ + ']')
                    + ", stages=" + stages + '}';
        }
    }

    private static final class Summary {
        private long keysWithMultipleCaptures;
        private long keysWithMultipleTickets;
        private long keysWithSupersedes;
        private long keysWithWorkSuperseded;
        private long keysWithStaleCommits;
        private long keysWithMultipleBlas;
        private long totalCaptures;
        private long totalTickets;
        private long totalSupersedes;
        private long totalWorkSuperseded;
        private long totalStaleCommits;
        private long totalBlas;
        private long directTickets;
        private long neighborOnlyTickets;
        private long materialOnlyTickets;
        private long vanillaAndRenderDirtyCaptureKeys;
        private long vanillaAndMutationCaptureKeys;

        private void record(SectionStats stats) {
            if (stats.sourceCapture > 1) keysWithMultipleCaptures++;
            if (stats.tickets > 1) keysWithMultipleTickets++;
            if (stats.supersedes > 0) keysWithSupersedes++;
            if (stats.workSuperseded > 0) keysWithWorkSuperseded++;
            if (stats.staleCommits > 0) keysWithStaleCommits++;
            if (stats.blas > 1) keysWithMultipleBlas++;
            totalCaptures += stats.sourceCapture;
            totalTickets += stats.tickets;
            totalSupersedes += stats.supersedes;
            totalWorkSuperseded += stats.workSuperseded;
            totalStaleCommits += stats.staleCommits;
            totalBlas += stats.blas;
            directTickets += stats.directTickets;
            neighborOnlyTickets += stats.neighborOnlyTickets;
            materialOnlyTickets += stats.materialOnlyTickets;
            if ((stats.captureSourceMask & (1 << 1)) != 0 && (stats.captureSourceMask & (1 << 4)) != 0) {
                vanillaAndRenderDirtyCaptureKeys++;
            }
            if ((stats.captureSourceMask & (1 << 1)) != 0 && (stats.captureSourceMask & (1 << 5)) != 0) {
                vanillaAndMutationCaptureKeys++;
            }
        }

        private String asLine() {
            return "key repeats: captures=" + totalCaptures + "/keysMultiple=" + keysWithMultipleCaptures
                    + " tickets=" + totalTickets + "/keysMultiple=" + keysWithMultipleTickets
                    + " queueSupersedes=" + totalSupersedes + "/keys=" + keysWithSupersedes
                    + " workSuperseded=" + totalWorkSuperseded + "/keys=" + keysWithWorkSuperseded
                    + " staleCommits=" + totalStaleCommits + "/keys=" + keysWithStaleCommits
                    + " blas=" + totalBlas + "/keysMultiple=" + keysWithMultipleBlas
                    + " ticketSources={direct=" + directTickets
                    + ",neighborOnly=" + neighborOnlyTickets
                    + ",materialOnly=" + materialOnlyTickets + '}'
                    + " captureOverlap={vanillaRenderDirty=" + vanillaAndRenderDirtyCaptureKeys
                    + ",vanillaMutation=" + vanillaAndMutationCaptureKeys + '}';
        }
    }
}
