import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Streams smoke section-lifecycle events without materializing JFR JSON. */
public final class AnalyzeSectionLifecycleJfr {
    private static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.SectionLifecycle";
    private static final String SECTION_MESHER_EVENT = "top.ceroxe.mcvulkanrt.SectionMesherPhase";
    private static final String SECTION_MESHER_LOSS_EVENT = "top.ceroxe.mcvulkanrt.SectionMesherCaptureLoss";
    private static final String SECTION_TRACE_EVENT = "top.ceroxe.mcvulkanrt.SectionTrace";

    private AnalyzeSectionLifecycleJfr() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: AnalyzeSectionLifecycleJfr <recording.jfr>");
        }
        Map<StageKey, StageStats> stages = new HashMap<>();
        Map<SectionKey, SectionStats> sections = new HashMap<>();
        Map<MutationRevisionKey, MutationRevisionStats> mutationRevisions = new HashMap<>();
        Map<Integer, SnapshotStats> snapshots = new HashMap<>();
        long events = 0L;
        long maxSequence = 0L;
        long maxDropped = 0L;
        long mesherEvents = 0L;
        long longestMesherNanos = 0L;
        long mesherCaptureLossLowerBound = 0L;
        long jfrDataLossBytes = 0L;
        Map<String, OracleStats> oracleOutcomes = new HashMap<>();
        Map<SectionKey, OracleSectionStats> oracleSections = new HashMap<>();

        try (RecordingFile recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String eventName = event.getEventType().getName();
                if (SECTION_MESHER_EVENT.equals(eventName)) {
                    mesherEvents++;
                    longestMesherNanos = Math.max(longestMesherNanos, event.getLong("totalNanos"));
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
                int sourceFlags = event.getInt("sourceFlags");
                int queueDepth = event.getInt("queueDepth");
                var timestamp = event.getStartTime();
                long eventNanos = Math.addExact(
                        Math.multiplyExact(timestamp.getEpochSecond(), 1_000_000_000L),
                        timestamp.getNano()
                );

                maxSequence = Math.max(maxSequence, sequence);
                maxDropped = Math.max(maxDropped, event.getLong("droppedBefore"));
                stages.computeIfAbsent(new StageKey(stage, source, outcome), ignored -> new StageStats())
                        .record(key, identity, queueDepth);
                sections.computeIfAbsent(key, ignored -> new SectionStats())
                        .record(stage, source, identity, generation, revision, sourceFlags);
                if (revision >= 0L && (source == 5 || (sourceFlags & 2) != 0)) {
                    mutationRevisions.computeIfAbsent(
                            new MutationRevisionKey(key, revision),
                            ignored -> new MutationRevisionStats()
                    ).record(stage, eventNanos);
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
        for (SectionStats section : sections.values()) {
            summary.record(section);
        }
        System.out.println(summary.asLine());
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
        System.out.println("block mutation latency: key revision ticket->workCompleteMs ticket->blasMs "
                + "ticket->targetMs ticket->activeReadyMs ticket->presentedMs firstMissingStage");
        mutationRevisions.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<MutationRevisionKey, MutationRevisionStats>>comparingLong(
                                entry -> entry.getValue().anchorNanos()
                        )
                        .thenComparing(Map.Entry::getKey))
                .forEach(entry -> System.out.println(entry.getKey().key() + " "
                        + entry.getKey().revision() + " " + entry.getValue().asLine()));
    }

    private record StageKey(int stage, int source, int outcome) implements Comparable<StageKey> {
        @Override
        public int compareTo(StageKey other) {
            int result = Integer.compare(stage, other.stage);
            if (result == 0) result = Integer.compare(source, other.source);
            return result == 0 ? Integer.compare(outcome, other.outcome) : result;
        }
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
        private long ticketNanos = Long.MAX_VALUE;
        private long workCompleteNanos = Long.MAX_VALUE;
        private long blasNanos = Long.MAX_VALUE;
        private long targetNanos = Long.MAX_VALUE;
        private long activeReadyNanos = Long.MAX_VALUE;
        private long presentedNanos = Long.MAX_VALUE;

        private void record(int stage, long eventNanos) {
            if (stage == 6) ticketNanos = Math.min(ticketNanos, eventNanos);
            else if (stage == 10) workCompleteNanos = Math.min(workCompleteNanos, eventNanos);
            else if (stage == 14) blasNanos = Math.min(blasNanos, eventNanos);
            else if (stage == 18) targetNanos = Math.min(targetNanos, eventNanos);
            else if (stage == 19) activeReadyNanos = Math.min(activeReadyNanos, eventNanos);
            else if (stage == 20) presentedNanos = Math.min(presentedNanos, eventNanos);
        }

        private long anchorNanos() {
            return ticketNanos != Long.MAX_VALUE ? ticketNanos : targetNanos;
        }

        private String asLine() {
            return latencyMillis(workCompleteNanos) + " " + latencyMillis(blasNanos) + " "
                    + latencyMillis(targetNanos) + " " + latencyMillis(activeReadyNanos) + " "
                    + latencyMillis(presentedNanos) + " " + firstMissingStage();
        }

        private String latencyMillis(long stageNanos) {
            long anchor = anchorNanos();
            if (anchor == Long.MAX_VALUE || stageNanos == Long.MAX_VALUE || stageNanos < anchor) {
                return "-";
            }
            return String.format("%.3f", (stageNanos - anchor) / 1_000_000.0);
        }

        private String firstMissingStage() {
            if (ticketNanos == Long.MAX_VALUE) return "CPU_TICKET";
            if (workCompleteNanos == Long.MAX_VALUE) return "CPU_WORK_COMPLETE";
            if (blasNanos == Long.MAX_VALUE) return "BLAS_ENQUEUE";
            if (targetNanos == Long.MAX_VALUE) return "TARGET_CAPTURED";
            if (activeReadyNanos == Long.MAX_VALUE) return "ACTIVE_READY";
            if (presentedNanos == Long.MAX_VALUE) return "PRESENTED";
            return "NONE";
        }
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
