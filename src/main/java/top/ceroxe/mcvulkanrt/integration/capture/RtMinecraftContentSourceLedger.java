package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Render-thread source accounting. Every submitted final draw is classified once; sources that
 * bypass the staged feature buffer remain explicit gaps instead of silently disappearing.
 */
public final class RtMinecraftContentSourceLedger {
    private static final long MAX_COUNT = 1_000_000_000L;
    private static final int SOURCE_COUNT = RtMinecraftContentSource.values().length;
    private static final AtomicReference<Counts[]> COUNTS = new AtomicReference<>(newCounts());

    static {
        reset();
    }

    private RtMinecraftContentSourceLedger() { }

    public static void reset() {
        Counts[] replacement = newCounts();
        // These renderers write directly to GPU buffers in vanilla 26.2 and therefore do not
        // cross StagedVertexBuffer. Keeping them explicit is a correctness gate, not a fallback.
        replacement[RtMinecraftContentSource.SKY.ordinal()].unsupported = 1L;
        replacement[RtMinecraftContentSource.CLOUD.ordinal()].unsupported = 1L;
        replacement[RtMinecraftContentSource.WEATHER.ordinal()].unsupported = 1L;
        replacement[RtMinecraftContentSource.WORLD_BORDER.ordinal()].unsupported = 1L;
        COUNTS.set(replacement);
    }

    public static void markUploaded(RtMinecraftContentSource source) {
        Counts value = counts(COUNTS.get(), source);
        value.uploaded = increment(value.uploaded);
    }

    public static void markCaptured(RtMinecraftContentSource source) {
        Counts value = counts(COUNTS.get(), source);
        value.captured = increment(value.captured);
    }

    public static void markUnassociated(RtMinecraftContentSource source) {
        Counts value = counts(COUNTS.get(), source);
        value.unassociated = increment(value.unassociated);
    }

    public static void markUnsupported(RtMinecraftContentSource source) {
        Counts value = counts(COUNTS.get(), source);
        value.unsupported = increment(value.unsupported);
    }

    public static Snapshot snapshot() {
        EnumMap<RtMinecraftContentSource, CountsView> copy =
                new EnumMap<>(RtMinecraftContentSource.class);
        Counts[] counts = COUNTS.get();
        RtMinecraftContentSource[] sources = RtMinecraftContentSource.values();
        for (int index = 0; index < sources.length; index++) {
            Counts value = counts[index];
            copy.put(sources[index], new CountsView(
                    value.uploaded, value.captured, value.unassociated, value.unsupported));
        }
        return new Snapshot(Map.copyOf(copy));
    }

    private static Counts counts(Counts[] counts, RtMinecraftContentSource source) {
        return counts[(source == null ? RtMinecraftContentSource.UNKNOWN : source).ordinal()];
    }

    private static long increment(long value) {
        return value >= MAX_COUNT ? MAX_COUNT : value + 1L;
    }

    private static final class Counts {
        private volatile long uploaded;
        private volatile long captured;
        private volatile long unassociated;
        private volatile long unsupported;

    }

    private static Counts[] newCounts() {
        Counts[] counts = new Counts[SOURCE_COUNT];
        for (int index = 0; index < counts.length; index++) counts[index] = new Counts();
        return counts;
    }

    public record Snapshot(Map<RtMinecraftContentSource, CountsView> sources) {
        public Snapshot {
            sources = Map.copyOf(sources);
        }

        public CountsView source(RtMinecraftContentSource source) {
            return sources.getOrDefault(source, new CountsView(0L, 0L, 0L, 0L));
        }
    }

    public record CountsView(long uploaded, long captured, long unassociated, long unsupported) { }
}
