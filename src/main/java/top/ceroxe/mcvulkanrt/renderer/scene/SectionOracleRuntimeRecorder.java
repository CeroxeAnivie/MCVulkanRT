package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Opt-in, bounded runtime recorder for the dynamic section-oracle protocol.
 *
 * <p>The recorder consumes facts at their existing ownership boundaries. It
 * never infers a player action from a resulting block-state change: an
 * unlabelled geometry mutation remains {@code SOURCE_MUTATION}. Fluid and light
 * events are selected only when the immutable snapshots prove that all other
 * semantic fields stayed equal.</p>
 */
public final class SectionOracleRuntimeRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.oracleReplay.enabled");
    private static final int MAX_SECTIONS = boundedPositiveIntProperty(
            "mcvulkanrt.oracleReplay.maxSections", 128, 1_024
    );
    private static final int MAX_EVENTS = boundedPositiveIntProperty(
            "mcvulkanrt.oracleReplay.maxEvents", 256, 4_096
    );
    private static final String OUTPUT_DIRECTORY = System.getProperty(
            "mcvulkanrt.oracleReplay.outputDirectory", ""
    ).trim();
    private static final AtomicLong NEXT_SESSION = new AtomicLong();
    private static final AtomicBoolean FAILURE_DUMPED = new AtomicBoolean();
    private static final Map<SectionKey, TrackedSection> SECTIONS = new LinkedHashMap<>();
    private static final Map<Long, Publication> PUBLICATIONS = new LinkedHashMap<>();
    private static final Map<Long, Publication> FRAMES = new LinkedHashMap<>();
    private static final Map<SectionKey, Long> EMITTED_SECTIONS = new LinkedHashMap<>();
    private static final List<SectionOracleReplay.Event> EVENTS = new ArrayList<>();
    private static long sessionId;
    private static long droppedTracePairs;
    private static long droppedEvents;
    private static boolean failurePending;

    private SectionOracleRuntimeRecorder() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static synchronized void reset() {
        if (!ENABLED) {
            return;
        }
        SECTIONS.clear();
        PUBLICATIONS.clear();
        FRAMES.clear();
        EMITTED_SECTIONS.clear();
        EVENTS.clear();
        sessionId = NEXT_SESSION.incrementAndGet();
        droppedTracePairs = 0L;
        droppedEvents = 0L;
        failurePending = false;
        FAILURE_DUMPED.set(false);
    }

    public static synchronized void recordTracePair(
            SectionVoxelSnapshot snapshot,
            long contentRevision,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt,
            boolean matches
    ) {
        if (!ENABLED || snapshot == null || vanilla == null || rt == null || contentRevision < 0L) {
            return;
        }
        SectionKey key = snapshot.key();
        if (!key.equals(vanilla.key()) || !key.equals(rt.key())) {
            return;
        }
        TrackedSection previous = SECTIONS.get(key);
        if (previous == null && SECTIONS.size() >= MAX_SECTIONS) {
            droppedTracePairs++;
            failurePending |= !matches;
            return;
        }
        SectionOracleReplay.EventKind kind = classify(previous == null ? null : previous.snapshot, snapshot);
        SECTIONS.put(key, new TrackedSection(
                snapshot,
                vanillaWithRevision(vanilla, contentRevision),
                rt,
                contentRevision,
                -1L,
                -1L,
                kind,
                previous == null ? -1L : previous.emittedContentRevision
        ));
        failurePending |= !matches;
    }

    public static synchronized void recordBlasActive(SectionKey key, long contentRevision, long blasGeneration) {
        if (!ENABLED || key == null || contentRevision < 0L || blasGeneration < 0L) {
            return;
        }
        TrackedSection section = SECTIONS.get(key);
        if (section != null && section.contentRevision == contentRevision) {
            section.blasGeneration = blasGeneration;
        }
    }

    public static synchronized void recordTlasBound(SectionKey key, long contentRevision, long tlasRevision) {
        if (!ENABLED || key == null || contentRevision < 0L || tlasRevision < 0L) {
            return;
        }
        TrackedSection section = SECTIONS.get(key);
        if (section != null && section.contentRevision == contentRevision) {
            section.boundTlasRevision = tlasRevision;
        }
    }

    public static synchronized void recordPublication(
            long publicationGeneration,
            long worldTlasRevision,
            Map<SectionKey, Long> sectionContentRevisions
    ) {
        if (!ENABLED || publicationGeneration < 0L || worldTlasRevision < 0L) {
            return;
        }
        putBounded(PUBLICATIONS, publicationGeneration, new Publication(
                worldTlasRevision,
                SectionRevisionSnapshot.copyOf(sectionContentRevisions)
        ));
    }

    public static synchronized void recordDispatch(long frameSequence, long publicationGeneration) {
        if (!ENABLED || frameSequence < 0L || publicationGeneration < 0L) {
            return;
        }
        Publication publication = PUBLICATIONS.get(publicationGeneration);
        if (publication != null) {
            putBounded(FRAMES, frameSequence, publication);
        }
    }

    public static synchronized void recordPresentation(long frameSequence, boolean accepted) {
        if (!ENABLED || frameSequence < 0L) {
            return;
        }
        Publication publication = FRAMES.get(frameSequence);
        if (publication == null) {
            droppedEvents++;
            return;
        }
        long tlasRevision = publication.tlasRevision();
        if (EVENTS.size() >= MAX_EVENTS) {
            droppedEvents++;
            return;
        }
        List<SectionOracleReplay.SectionUpdate> updates = new ArrayList<>(SECTIONS.size());
        List<SectionKey> removedSections = EMITTED_SECTIONS.keySet().stream()
                .filter(key -> !publication.sectionContentRevisions().containsKey(key))
                .toList();
        SectionOracleReplay.EventKind eventKind = SectionOracleReplay.EventKind.WAIT_STABLE;
        for (Map.Entry<SectionKey, TrackedSection> entry : SECTIONS.entrySet()) {
            TrackedSection section = entry.getValue();
            Long publishedContentRevision = publication.sectionContentRevisions().get(entry.getKey());
            if (publishedContentRevision == null || publishedContentRevision != section.contentRevision) {
                continue;
            }
            if (section.blasGeneration < 0L || section.boundTlasRevision != tlasRevision) {
                continue;
            }
            boolean changed = section.emittedContentRevision != section.contentRevision;
            if (changed && eventKind == SectionOracleReplay.EventKind.WAIT_STABLE) {
                eventKind = section.pendingKind;
            } else if (changed && eventKind != section.pendingKind) {
                eventKind = SectionOracleReplay.EventKind.SOURCE_MUTATION;
            }
            updates.add(new SectionOracleReplay.SectionUpdate(
                    entry.getKey(),
                    changed,
                    section.contentRevision,
                    section.blasGeneration,
                    section.boundTlasRevision,
                    section.vanilla,
                    section.rt
            ));
        }
        if (!removedSections.isEmpty() && eventKind == SectionOracleReplay.EventKind.WAIT_STABLE) {
            eventKind = SectionOracleReplay.EventKind.UNLOAD;
        } else if (!removedSections.isEmpty()) {
            eventKind = SectionOracleReplay.EventKind.SOURCE_MUTATION;
        }
        EVENTS.add(new SectionOracleReplay.Event(eventKind, removedSections, updates, tlasRevision, accepted));
        for (SectionKey removedSection : removedSections) {
            EMITTED_SECTIONS.remove(removedSection);
            TrackedSection tracked = SECTIONS.get(removedSection);
            if (tracked != null) {
                tracked.emittedContentRevision = -1L;
                tracked.pendingKind = SectionOracleReplay.EventKind.LOAD;
            }
        }
        for (TrackedSection section : SECTIONS.values()) {
            if (section.boundTlasRevision == tlasRevision && section.blasGeneration >= 0L) {
                section.emittedContentRevision = section.contentRevision;
                section.pendingKind = SectionOracleReplay.EventKind.WAIT_STABLE;
            }
        }
        for (SectionOracleReplay.SectionUpdate update : updates) {
            EMITTED_SECTIONS.put(update.key(), update.contentRevision());
        }
        if (failurePending && accepted) {
            dumpFailureIfConfigured(frameSequence);
        }
    }

    public static synchronized SectionOracleReplayBundle snapshot() {
        return new SectionOracleReplayBundle(
                SectionOracleReplayBundle.FORMAT_VERSION,
                sessionId,
                droppedTracePairs,
                droppedEvents,
                EVENTS
        );
    }

    public static synchronized Path write(Path outputFile) throws IOException {
        Objects.requireNonNull(outputFile, "outputFile");
        Path target = outputFile.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("oracle replay output requires a parent directory");
        }
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                SectionOracleReplayCodec.write(snapshot(), output);
            }
            try {
                return Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailure) {
                return Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void dumpFailureIfConfigured(long frameSequence) {
        if (OUTPUT_DIRECTORY.isEmpty() || !FAILURE_DUMPED.compareAndSet(false, true)) {
            return;
        }
        try {
            Path target = Path.of(OUTPUT_DIRECTORY).resolve(
                    "runtime-oracle-session-" + sessionId + "-frame-" + frameSequence + ".mcor"
            );
            Path written = write(target);
            top.ceroxe.mcvulkanrt.renderer.RendererLog.warn("RT dynamic oracle replay artifact written: {}", written);
        } catch (IOException | RuntimeException failure) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.warn("RT dynamic oracle replay artifact write failed", failure);
        }
    }

    private static SectionRenderTrace vanillaWithRevision(SectionRenderTrace trace, long contentRevision) {
        if (trace.contentRevision() == contentRevision) {
            return trace;
        }
        return new SectionRenderTrace(
                trace.formatVersion(), trace.source(), trace.key(), contentRevision, trace.quads()
        );
    }

    private static SectionOracleReplay.EventKind classify(
            SectionVoxelSnapshot previous,
            SectionVoxelSnapshot current
    ) {
        if (previous == null) {
            return SectionOracleReplay.EventKind.LOAD;
        }
        if (previous.hasSameVoxelContent(current)) {
            return SectionOracleReplay.EventKind.WAIT_STABLE;
        }
        if (sameNonFluidFacts(previous, current) && !sameFluidFacts(previous, current)) {
            return SectionOracleReplay.EventKind.FLUID_TICK;
        }
        if (sameNonLightFacts(previous, current) && !sameLightFacts(previous, current)) {
            return SectionOracleReplay.EventKind.NEIGHBOR_LIGHT;
        }
        return SectionOracleReplay.EventKind.SOURCE_MUTATION;
    }

    private static boolean sameFluidFacts(SectionVoxelSnapshot left, SectionVoxelSnapshot right) {
        return Arrays.equals(left.fluidBlockStateIds(), right.fluidBlockStateIds())
                && Arrays.equals(left.fluidTypeIds(), right.fluidTypeIds())
                && Arrays.equals(left.fluidAmounts(), right.fluidAmounts())
                && Arrays.equals(left.fluidFlowX(), right.fluidFlowX())
                && Arrays.equals(left.fluidFlowZ(), right.fluidFlowZ())
                && left.hasFluid() == right.hasFluid();
    }

    private static boolean sameNonFluidFacts(SectionVoxelSnapshot left, SectionVoxelSnapshot right) {
        return Arrays.equals(left.blockStateIds(), right.blockStateIds())
                && Arrays.equals(left.mapColors(), right.mapColors())
                && Arrays.equals(left.blockTintLayer0Colors(), right.blockTintLayer0Colors())
                && Arrays.equals(left.blockTintLayer1Colors(), right.blockTintLayer1Colors())
                && Arrays.equals(left.blockTintLayer2Colors(), right.blockTintLayer2Colors())
                && Arrays.equals(left.blockTintLayer3Colors(), right.blockTintLayer3Colors())
                && Arrays.equals(left.fluidMapColors(), right.fluidMapColors())
                && Arrays.equals(left.lightEmissions(), right.lightEmissions())
                && Arrays.equals(left.materialFlags(), right.materialFlags())
                && Arrays.equals(left.shadeBrightnesses(), right.shadeBrightnesses())
                && left.hasOnlyAir() == right.hasOnlyAir()
                && sameBoundary(left, right);
    }

    private static boolean sameLightFacts(SectionVoxelSnapshot left, SectionVoxelSnapshot right) {
        if (!samePackedLight(left.mapColors(), right.mapColors())) {
            return false;
        }
        return Arrays.equals(left.lightEmissions(), right.lightEmissions())
                && Arrays.equals(left.shadeBrightnesses(), right.shadeBrightnesses())
                && sameBoundary(left, right);
    }

    private static boolean sameNonLightFacts(SectionVoxelSnapshot left, SectionVoxelSnapshot right) {
        return Arrays.equals(left.blockStateIds(), right.blockStateIds())
                && sameFluidFacts(left, right)
                && sameMapColorRgb(left.mapColors(), right.mapColors())
                && Arrays.equals(left.blockTintLayer0Colors(), right.blockTintLayer0Colors())
                && Arrays.equals(left.blockTintLayer1Colors(), right.blockTintLayer1Colors())
                && Arrays.equals(left.blockTintLayer2Colors(), right.blockTintLayer2Colors())
                && Arrays.equals(left.blockTintLayer3Colors(), right.blockTintLayer3Colors())
                && Arrays.equals(left.materialFlags(), right.materialFlags())
                && left.hasOnlyAir() == right.hasOnlyAir()
                && sameBoundary(left, right);
    }

    private static boolean samePackedLight(int[] left, int[] right) {
        if (left.length != right.length) {
            return false;
        }
        for (int index = 0; index < left.length; index++) {
            if (SectionVoxelSnapshot.packedLight(left[index]) != SectionVoxelSnapshot.packedLight(right[index])) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameMapColorRgb(int[] left, int[] right) {
        if (left.length != right.length) {
            return false;
        }
        for (int index = 0; index < left.length; index++) {
            if (SectionVoxelSnapshot.mapColorRgb(left[index]) != SectionVoxelSnapshot.mapColorRgb(right[index])) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameBoundary(SectionVoxelSnapshot left, SectionVoxelSnapshot right) {
        if (left.capturedBoundary() == null || right.capturedBoundary() == null) {
            return left.capturedBoundary() == right.capturedBoundary();
        }
        return left.capturedBoundary().hasSameContent(right.capturedBoundary());
    }

    private static <K, V> void putBounded(Map<K, V> map, K key, V value) {
        if (!map.containsKey(key) && map.size() >= MAX_EVENTS) {
            K oldest = map.keySet().iterator().next();
            map.remove(oldest);
        }
        map.put(key, value);
    }

    private static int boundedPositiveIntProperty(String name, int defaultValue, int maximum) {
        try {
            int value = Integer.getInteger(name, defaultValue);
            return value > 0 && value <= maximum ? value : defaultValue;
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    private static final class TrackedSection {
        private final SectionVoxelSnapshot snapshot;
        private final SectionRenderTrace vanilla;
        private final SectionRenderTrace rt;
        private final long contentRevision;
        private long blasGeneration;
        private long boundTlasRevision;
        private SectionOracleReplay.EventKind pendingKind;
        private long emittedContentRevision;

        private TrackedSection(
                SectionVoxelSnapshot snapshot,
                SectionRenderTrace vanilla,
                SectionRenderTrace rt,
                long contentRevision,
                long blasGeneration,
                long boundTlasRevision,
                SectionOracleReplay.EventKind pendingKind,
                long emittedContentRevision
        ) {
            this.snapshot = snapshot;
            this.vanilla = vanilla;
            this.rt = rt;
            this.contentRevision = contentRevision;
            this.blasGeneration = blasGeneration;
            this.boundTlasRevision = boundTlasRevision;
            this.pendingKind = pendingKind;
            this.emittedContentRevision = emittedContentRevision;
        }
    }

    private record Publication(long tlasRevision, Map<SectionKey, Long> sectionContentRevisions) {
    }
}
