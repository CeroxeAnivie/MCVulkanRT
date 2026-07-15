package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded, smoke-only causality recorder for the gap between Minecraft visibility and a CPU build ticket.
 *
 * <p>The hot path performs no logging. Events are retained in a fixed ring and emitted once, after the
 * authoritative first front has reached the committed CPU generation. This provides per-section evidence
 * without turning extraction or render scheduling into an I/O benchmark.</p>
 */
public final class RtForegroundAdmissionFlightRecorder {
    private static final int DEFAULT_CAPACITY = 8_192;
    private static final Recorder RECORDER = new Recorder(
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled"),
            DEFAULT_CAPACITY
    );

    private RtForegroundAdmissionFlightRecorder() {
    }

    public static void reset() {
        RECORDER.reset();
    }

    public static void observeVisibleAuthority(Set<SectionKey> sectionKeys) {
        RECORDER.observeVisibleAuthority(sectionKeys);
    }

    public static void recordSection(SectionKey key, String stage, String details) {
        RECORDER.recordSection(key, stage, details);
    }

    public static void recordChunk(ChunkKey key, String stage, String details) {
        RECORDER.recordChunk(key, stage, details);
    }

    public static void recordChunkSnapshot(ChunkSnapshot snapshot, String stage, String details) {
        RECORDER.recordChunkSnapshot(snapshot, stage, details);
    }

    public static void dumpOnce(Set<SectionKey> foregroundKeys) {
        RECORDER.dumpOnce(foregroundKeys);
    }

    static final class Recorder {
        private final boolean enabled;
        private final Event[] ring;
        private final Set<SectionKey> trackedSections = new HashSet<>();
        private final Set<SectionKey> visibleRecorded = new HashSet<>();
        private long nextSequence = 1L;
        private boolean dumped;

        Recorder(boolean enabled, int capacity) {
            if (capacity <= 0) {
                throw new IllegalArgumentException("capacity must be positive");
            }
            this.enabled = enabled;
            this.ring = new Event[capacity];
        }

        synchronized void reset() {
            java.util.Arrays.fill(ring, null);
            trackedSections.clear();
            visibleRecorded.clear();
            nextSequence = 1L;
            dumped = false;
        }

        synchronized void observeVisibleAuthority(Set<SectionKey> sectionKeys) {
            if (!enabled || dumped || sectionKeys == null || sectionKeys.isEmpty()) {
                return;
            }
            trackedSections.addAll(sectionKeys);
            for (SectionKey key : sectionKeys) {
                if (visibleRecorded.add(key)) {
                    append(key, "visibleAuthority", "visibleCount=" + sectionKeys.size());
                }
            }
        }

        synchronized void recordSection(SectionKey key, String stage, String details) {
            if (!enabled || dumped || key == null || !trackedSections.contains(key)) {
                return;
            }
            append(key, stage, details);
        }

        synchronized void recordChunk(ChunkKey key, String stage, String details) {
            if (!enabled || dumped || key == null) {
                return;
            }
            for (SectionKey sectionKey : trackedSections) {
                if (sectionKey.chunkKey().equals(key)) {
                    append(sectionKey, stage, details);
                }
            }
        }

        synchronized void recordChunkSnapshot(ChunkSnapshot snapshot, String stage, String details) {
            if (!enabled || dumped || snapshot == null) {
                return;
            }
            Set<SectionKey> extracted = new HashSet<>();
            snapshot.sections().forEach(section -> extracted.add(section.key()));
            for (SectionKey key : trackedSections) {
                if (!key.chunkKey().equals(snapshot.chunkKey())) {
                    continue;
                }
                append(
                        key,
                        extracted.contains(key) ? stage : stage + "Omitted",
                        details + ", extractedSections=" + snapshot.sectionCount()
                );
            }
        }

        synchronized void dumpOnce(Set<SectionKey> foregroundKeys) {
            if (!enabled || dumped || foregroundKeys == null || foregroundKeys.isEmpty()) {
                return;
            }
            dumped = true;
            List<Event> retained = snapshotEvents();
            long totalEvents = nextSequence - 1L;
            long overwritten = Math.max(0L, totalEvents - ring.length);
            StringBuilder trace = new StringBuilder(Math.max(256, retained.size() * 96));
            for (Event event : retained) {
                if (!foregroundKeys.contains(event.key())) {
                    continue;
                }
                if (!trace.isEmpty()) {
                    trace.append(" | ");
                }
                trace.append(event.asLogFragment());
            }
            MCVulkanRT.LOGGER.warn(
                    "rt first-front admission flight recorder: foreground={}, events={}, retained={}, overwritten={}, trace={}",
                    foregroundKeys.size(), totalEvents, retained.size(), overwritten, trace
            );
        }

        synchronized List<Event> snapshotEvents() {
            List<Event> events = new ArrayList<>(ring.length);
            for (Event event : ring) {
                if (event != null) {
                    events.add(event);
                }
            }
            events.sort(Comparator.comparingLong(Event::sequence));
            return List.copyOf(events);
        }

        private void append(SectionKey key, String stage, String details) {
            Objects.requireNonNull(key, "key");
            String checkedStage = Objects.requireNonNull(stage, "stage");
            long sequence = nextSequence++;
            int slot = (int) ((sequence - 1L) % ring.length);
            ring[slot] = new Event(
                    sequence,
                    RtTakeoverTimeline.elapsedMillis(),
                    key,
                    checkedStage,
                    details == null || details.isBlank() ? "none" : details
            );
        }
    }

    record Event(long sequence, long elapsedMillis, SectionKey key, String stage, String details) {
        String asLogFragment() {
            return "#" + sequence + "@" + elapsedMillis + "ms"
                    + "[key=" + key + ", stage=" + stage + ", " + details + ']';
        }
    }
}
