package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic, no-GPU event validator for Minecraft-style section mutations.
 *
 * <p>The replay accepts the same causal facts emitted by the runtime: source
 * content revision, paired section traces, BLAS/TLAS revision and presentation
 * admission. It rejects revision regression, stale presentation, and a trace
 * mismatch at the event where it first becomes observable.</p>
 */
public final class SectionOracleReplay {
    private final Map<SectionKey, SectionState> sections = new LinkedHashMap<>();
    private long latestTlasRevision = -1L;

    public Result apply(Event event) {
        Objects.requireNonNull(event, "event");
        Map<SectionKey, SectionState> candidate = new LinkedHashMap<>(sections);
        for (SectionKey removedSection : event.removedSections()) {
            candidate.remove(removedSection);
        }
        for (SectionUpdate update : event.updates()) {
            Result result = applySection(event.kind(), update, candidate);
            if (!result.accepted()) {
                return result;
            }
        }
        if (event.presentationAccepted() && event.tlasRevision() < latestTlasRevision) {
            return Result.rejected(event.kind(), null, "tlasRevisionRegressed", -1L);
        }
        if (event.presentationAccepted()) {
            for (Map.Entry<SectionKey, SectionState> entry : candidate.entrySet()) {
                if (entry.getValue().boundTlasRevision() != event.tlasRevision()) {
                    return Result.rejected(event.kind(), entry.getKey(), "presentationTlasMissingContent",
                            entry.getValue().contentRevision());
                }
            }
        }
        sections.clear();
        sections.putAll(candidate);
        latestTlasRevision = Math.max(latestTlasRevision, event.tlasRevision());
        return Result.accepted(event.kind());
    }

    private static Result applySection(
            EventKind kind,
            SectionUpdate update,
            Map<SectionKey, SectionState> candidate
    ) {
        Objects.requireNonNull(update, "update");
        if (!update.key().equals(update.vanilla().key()) || !update.key().equals(update.rt().key())) {
            return Result.rejected(kind, update.key(), "traceKeyMismatch", update.contentRevision());
        }
        SectionState previous = candidate.get(update.key());
        if (previous != null && update.contentRevision() < previous.contentRevision()) {
            return Result.rejected(kind, update.key(), "contentRevisionRegressed", update.contentRevision());
        }
        if (previous != null && !update.changed() && update.contentRevision() != previous.contentRevision()) {
            return Result.rejected(kind, update.key(), "unchangedSectionRevisionChanged", update.contentRevision());
        }
        if (previous != null && update.changed() && update.contentRevision() == previous.contentRevision()) {
            return Result.rejected(kind, update.key(), "changedSectionRevisionUnchanged", update.contentRevision());
        }
        if (update.blasGeneration() < 0L) {
            return Result.rejected(kind, update.key(), "blasMissingForContent", update.contentRevision());
        }
        if (update.boundTlasRevision() < 0L) {
            return Result.rejected(kind, update.key(), "tlasMissingForContent", update.contentRevision());
        }
        SectionRenderTraceComparator.Result parity = SectionRenderTraceComparator.compare(
                update.vanilla(), update.rt(), SectionRenderTraceComparator.Policy.geometryOnly()
        );
        if (!parity.matches()) {
            return Result.rejected(kind, update.key(), "trace." + parity.firstDifference().field(), update.contentRevision());
        }
        candidate.put(update.key(), new SectionState(
                update.contentRevision(), update.blasGeneration(), update.boundTlasRevision()
        ));
        return Result.accepted(kind);
    }

    public enum EventKind {
        LOAD,
        UNLOAD,
        WAIT_STABLE,
        SOURCE_MUTATION,
        DIG,
        PLACE,
        NEIGHBOR_LIGHT,
        FLUID_TICK,
        CAMERA_ENTER_MEDIUM,
        CAMERA_EXIT_MEDIUM
    }

    public record Event(
            EventKind kind,
            List<SectionKey> removedSections,
            List<SectionUpdate> updates,
            long tlasRevision,
            boolean presentationAccepted
    ) {
        public Event(EventKind kind, List<SectionUpdate> updates, long tlasRevision, boolean presentationAccepted) {
            this(kind, List.of(), updates, tlasRevision, presentationAccepted);
        }

        public Event {
            kind = Objects.requireNonNull(kind, "kind");
            removedSections = List.copyOf(Objects.requireNonNull(removedSections, "removedSections"));
            updates = List.copyOf(Objects.requireNonNull(updates, "updates"));
            if (tlasRevision < 0L) throw new IllegalArgumentException("tlasRevision must be non-negative");
            if (removedSections.size() != new java.util.LinkedHashSet<>(removedSections).size()) {
                throw new IllegalArgumentException("removed section keys must be unique");
            }
            for (SectionUpdate update : updates) {
                if (removedSections.contains(update.key())) {
                    throw new IllegalArgumentException("a section cannot be removed and updated in one event");
                }
            }
        }
    }

    public record SectionUpdate(
            SectionKey key,
            boolean changed,
            long contentRevision,
            long blasGeneration,
            long boundTlasRevision,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt
    ) {
        public SectionUpdate(
                SectionKey key,
                boolean changed,
                long contentRevision,
                long blasGeneration,
                SectionRenderTrace vanilla,
                SectionRenderTrace rt
        ) {
            this(key, changed, contentRevision, blasGeneration, blasGeneration, vanilla, rt);
        }

        public SectionUpdate {
            key = Objects.requireNonNull(key, "key");
            if (contentRevision < 0L || blasGeneration < 0L || boundTlasRevision < 0L) {
                throw new IllegalArgumentException("revisions and generations must be non-negative");
            }
            vanilla = Objects.requireNonNull(vanilla, "vanilla");
            rt = Objects.requireNonNull(rt, "rt");
        }
    }

    public record Result(boolean accepted, EventKind event, SectionKey key, String reason, long contentRevision) {
        static Result accepted(EventKind event) { return new Result(true, event, null, "accepted", -1L); }
        static Result rejected(EventKind event, SectionKey key, String reason, long revision) {
            return new Result(false, event, key, reason, revision);
        }
    }

    private record SectionState(long contentRevision, long blasGeneration, long boundTlasRevision) {
    }
}
