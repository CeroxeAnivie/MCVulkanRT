package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * Chunked primitive event storage.  The capture thread writes fixed-width
 * fields into the current chunk; no per-command event object or growing list is
 * allocated.  Sealing transfers the chunks to the worker package exactly once.
 */
public final class SemanticEventArena {
    public static final int CHUNK_SIZE = 1024;
    public static final int MAX_EVENTS = 4_000_000;
    /** Events retain immutable facts through a bounded identity table. */
    public static final int MAX_REFERENCES = 1_000_000;
    private static final int MAX_REJECTIONS = 64;
    private static final SemanticEventType[] EVENT_TYPES = SemanticEventType.values();

    private Chunk[] chunks = new Chunk[16];
    private int chunkCount;
    private int size;
    private int rejectionCount;
    private String[] rejectionReasons = new String[8];
    private Object[] references = new Object[256];
    private int referenceCount;
    private final IdentityHashMap<Object, Integer> referenceIds = new IdentityHashMap<>();
    private boolean referenceOverflowReported;
    private boolean sealed;

    public int size() {
        return size;
    }

    public int rejectionCount() {
        return rejectionCount;
    }

    /**
     * Replays the mutable prefix without sealing it. This is used only by
     * high-observation source witnesses immediately before a terminal submit,
     * so late pipeline patches are included without maintaining a second
     * mutable history on the capture thread.
     */
    public void replay(EventConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        int remaining = size;
        for (Chunk chunk : chunks) {
            if (chunk == null) break;
            int count = Math.min(chunk.size, remaining);
            for (int i = 0; i < count; i++) {
                SemanticEventType type = EVENT_TYPES[chunk.types[i] & 0xff];
                if (type == SemanticEventType.DIRECT_DRAW) {
                    consumer.accept(type, chunk.drawPass[i], (int) (chunk.drawPacked0[i] >> 32),
                            (int) chunk.drawPacked0[i], (int) (chunk.drawPacked1[i] >> 32),
                            (int) chunk.drawPacked1[i], (int) (chunk.drawPacked2[i] >> 32),
                            (int) chunk.drawPacked2[i], resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                } else if (type == SemanticEventType.DYNAMIC_UNIFORM) {
                    consumer.accept(type, chunk.uniformPass[i], chunk.uniformLength[i], 0L, 0L,
                            chunk.uniformBufferId[i], chunk.uniformOffset[i], chunk.uniformGeneration[i],
                            resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                } else {
                    consumer.accept(type, chunk.a[i], chunk.b[i], chunk.c[i], chunk.d[i],
                            chunk.e[i], chunk.f[i], chunk.g[i], resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                }
            }
            remaining -= count;
            if (remaining <= 0) break;
        }
    }

    public int append(SemanticEventType type, long a, long b, long c, long d,
            Object ref0, Object ref1) {
        return append(type, a, b, c, d, 0L, 0L, 0L, ref0, ref1);
    }

    /**
     * Appends a fixed-width event without boxing draw-only scalar facts.  The
     * extra slots are deliberately part of the arena rather than a per-draw
     * descriptor object: direct draw instance parameters and index encoding
     * therefore remain primitive all the way through worker replay.
     */
    public int append(SemanticEventType type, long a, long b, long c, long d,
            long e, long f, long g, Object ref0, Object ref1) {
        Objects.requireNonNull(type, "type");
        if (sealed) throw new IllegalStateException("event arena is sealed");
        // DIRECT_DRAW has a compact replay lane. Keep the general append API
        // semantically equivalent to appendDirectDraw; otherwise a caller
        // would write the scalar values into the ordinary lane while replay
        // reads the still-zero compact lane. References are retained because
        // host fixtures use them to carry ownership invalidation witnesses.
        if (type == SemanticEventType.DIRECT_DRAW) {
            if (b < Integer.MIN_VALUE || b > Integer.MAX_VALUE || c < Integer.MIN_VALUE || c > Integer.MAX_VALUE
                    || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE || e < Integer.MIN_VALUE || e > Integer.MAX_VALUE
                    || f < Integer.MIN_VALUE || f > Integer.MAX_VALUE || g < Integer.MIN_VALUE || g > Integer.MAX_VALUE) {
                reject("direct draw scalar exceeds the bounded descriptor");
                return -1;
            }
            int eventIndex = reserve(type);
            if (eventIndex < 0) return eventIndex;
            Chunk chunk = chunks[eventIndex / CHUNK_SIZE];
            int index = eventIndex % CHUNK_SIZE;
            chunk.drawPass[index] = a;
            chunk.drawPacked0[index] = ((long) b << 32) | (c & 0xffffffffL);
            chunk.drawPacked1[index] = ((long) d << 32) | (e & 0xffffffffL);
            chunk.drawPacked2[index] = ((long) f << 32) | (g & 0xffffffffL);
            chunk.ref0[index] = intern(ref0);
            chunk.ref1[index] = intern(ref1);
            return eventIndex;
        }
        if (size >= MAX_EVENTS) {
            reject("event arena limit exceeded");
            return -1;
        }
        int chunkIndex = size / CHUNK_SIZE;
        int offset = size % CHUNK_SIZE;
        if (chunkIndex >= chunks.length) chunks = Arrays.copyOf(chunks, chunks.length * 2);
        if (chunkIndex >= chunkCount) {
            chunks[chunkIndex] = new Chunk();
            chunkCount = chunkIndex + 1;
        }
        Chunk chunk = chunks[chunkIndex];
        chunk.types[offset] = (byte) type.ordinal();
        chunk.a[offset] = a;
        chunk.b[offset] = b;
        chunk.c[offset] = c;
        chunk.d[offset] = d;
        chunk.e[offset] = e;
        chunk.f[offset] = f;
        chunk.g[offset] = g;
        chunk.ref0[offset] = intern(ref0);
        chunk.ref1[offset] = intern(ref1);
        chunk.size = offset + 1;
        size++;
        return size - 1;
    }

    /** Compact primitive lane for the dominant direct-draw event. */
    public int appendDirectDraw(long passId, int baseVertex, int firstIndex, int count,
            int indexType, int instanceCount, int firstInstance) {
        int eventIndex = reserve(SemanticEventType.DIRECT_DRAW);
        if (eventIndex < 0) return eventIndex;
        Chunk chunk = chunks[eventIndex / CHUNK_SIZE];
        int index = eventIndex % CHUNK_SIZE;
        chunk.drawPass[index] = passId;
        chunk.drawPacked0[index] = ((long) baseVertex << 32) | (firstIndex & 0xffffffffL);
        chunk.drawPacked1[index] = ((long) count << 32) | (indexType & 0xffffffffL);
        chunk.drawPacked2[index] = ((long) instanceCount << 32) | (firstInstance & 0xffffffffL);
        return eventIndex;
    }

    /** Compact primitive lane for dynamic uniform binds. */
    public int appendDynamicUniform(long passId, long readableLength, long bufferId,
            long offsetValue, long generation, Object name, Object state) {
        int eventIndex = reserve(SemanticEventType.DYNAMIC_UNIFORM);
        if (eventIndex < 0) return eventIndex;
        Chunk chunk = chunks[eventIndex / CHUNK_SIZE];
        int index = eventIndex % CHUNK_SIZE;
        chunk.uniformPass[index] = passId;
        chunk.uniformLength[index] = readableLength;
        chunk.uniformBufferId[index] = bufferId;
        chunk.uniformOffset[index] = offsetValue;
        chunk.uniformGeneration[index] = generation;
        chunk.ref0[index] = intern(name);
        chunk.ref1[index] = intern(state);
        return eventIndex;
    }

    private int reserve(SemanticEventType type) {
        Objects.requireNonNull(type, "type");
        if (sealed) throw new IllegalStateException("event arena is sealed");
        if (size >= MAX_EVENTS) {
            reject("event arena limit exceeded");
            return -1;
        }
        int chunkIndex = size / CHUNK_SIZE;
        int offset = size % CHUNK_SIZE;
        if (chunkIndex >= chunks.length) chunks = Arrays.copyOf(chunks, chunks.length * 2);
        if (chunkIndex >= chunkCount) {
            chunks[chunkIndex] = new Chunk();
            chunkCount = chunkIndex + 1;
        }
        Chunk chunk = chunks[chunkIndex];
        chunk.types[offset] = (byte) type.ordinal();
        chunk.size = offset + 1;
        size++;
        return size - 1;
    }

    /** Patches a scalar fact after a linked-program callback arrives late. */
    public void patchLong(int eventIndex, int slot, long value) {
        if (sealed) throw new IllegalStateException("event arena is sealed");
        if (eventIndex < 0 || eventIndex >= size) return;
        if (slot < 0 || slot > 6) throw new IllegalArgumentException("event scalar slot must be 0..6");
        Chunk chunk = chunks[eventIndex / CHUNK_SIZE];
        int offset = eventIndex % CHUNK_SIZE;
        switch (slot) {
            case 0 -> chunk.a[offset] = value;
            case 1 -> chunk.b[offset] = value;
            case 2 -> chunk.c[offset] = value;
            case 3 -> chunk.d[offset] = value;
            case 4 -> chunk.e[offset] = value;
            case 5 -> chunk.f[offset] = value;
            case 6 -> chunk.g[offset] = value;
            default -> throw new AssertionError(slot);
        }
    }

    /** Patches a late linked fact into the already-captured fixed-width event. */
    public void patchRef(int eventIndex, int slot, Object value) {
        if (sealed) throw new IllegalStateException("event arena is sealed");
        if (eventIndex < 0 || eventIndex >= size) return;
        if (slot != 0 && slot != 1) throw new IllegalArgumentException("event reference slot must be 0 or 1");
        Chunk chunk = chunks[eventIndex / CHUNK_SIZE];
        int offset = eventIndex % CHUNK_SIZE;
        if (slot == 0) chunk.ref0[offset] = intern(value);
        else chunk.ref1[offset] = intern(value);
    }

    public void reject(String reason) {
        if (rejectionCount < MAX_REJECTIONS) {
            if (rejectionCount >= rejectionReasons.length) {
                rejectionReasons = Arrays.copyOf(rejectionReasons, rejectionReasons.length * 2);
            }
            rejectionReasons[rejectionCount] = reason == null || reason.isBlank()
                    ? "unspecified semantic rejection" : reason;
        }
        rejectionCount++;
        if (!sealed && size < MAX_EVENTS) {
            append(SemanticEventType.REJECTION, rejectionCount, 0L, 0L, 0L,
                    rejectionCount <= MAX_REJECTIONS ? rejectionReasons[Math.min(rejectionCount - 1, MAX_REJECTIONS - 1)] : null,
                    null);
        }
    }

    public Frozen seal() {
        if (sealed) throw new IllegalStateException("event arena already sealed");
        sealed = true;
        return new Frozen(Arrays.copyOf(chunks, chunkCount), size, rejectionCount,
                Arrays.copyOf(rejectionReasons, Math.min(rejectionCount, MAX_REJECTIONS)),
                Arrays.copyOf(references, referenceCount + 1));
    }

    private int intern(Object value) {
        if (value == null) return 0;
        Integer existing = referenceIds.get(value);
        if (existing != null) return existing;
        if (referenceCount >= MAX_REFERENCES) {
            if (!referenceOverflowReported) {
                referenceOverflowReported = true;
                reject("event reference table limit exceeded");
            }
            return 0;
        }
        if (referenceCount + 1 >= references.length) {
            references = Arrays.copyOf(references,
                    Math.min(MAX_REFERENCES + 1, references.length * 2));
        }
        int id = ++referenceCount;
        references[id] = value;
        referenceIds.put(value, id);
        return id;
    }

    private Object resolve(int referenceId) {
        return referenceId <= 0 || referenceId >= references.length ? null : references[referenceId];
    }

    public static final class Frozen {
        private final Chunk[] chunks;
        private final int size;
        private final int rejectionCount;
        private final String[] rejectionReasons;
        private final Object[] references;

        private Frozen(Chunk[] chunks, int size, int rejectionCount, String[] rejectionReasons,
                Object[] references) {
            this.chunks = chunks;
            this.size = size;
            this.rejectionCount = rejectionCount;
            this.rejectionReasons = rejectionReasons;
            this.references = references;
        }

        public int size() { return size; }
        public int rejectionCount() { return rejectionCount; }
        /** Number of immutable fact references retained by this frozen stream. */
        public int referenceCount() { return Math.max(0, references.length - 1); }
        /** Conservative retained-byte estimate used by bounded admission. */
        public long retainedBytesEstimate() {
            return Math.addExact(Math.multiplyExact((long) size, 80L),
                    Math.multiplyExact((long) references.length, 8L));
        }
        public String[] rejectionReasons() { return rejectionReasons.clone(); }

        public void replay(EventConsumer consumer) {
            Objects.requireNonNull(consumer, "consumer");
            int remaining = size;
            for (Chunk chunk : chunks) {
                int count = Math.min(chunk.size, remaining);
                for (int i = 0; i < count; i++) {
                    SemanticEventType type = EVENT_TYPES[chunk.types[i] & 0xff];
                    if (type == SemanticEventType.DIRECT_DRAW) {
                        consumer.accept(type, chunk.drawPass[i], (int) (chunk.drawPacked0[i] >> 32),
                                (int) chunk.drawPacked0[i], (int) (chunk.drawPacked1[i] >> 32),
                                (int) chunk.drawPacked1[i], (int) (chunk.drawPacked2[i] >> 32),
                                (int) chunk.drawPacked2[i], resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                    } else if (type == SemanticEventType.DYNAMIC_UNIFORM) {
                        consumer.accept(type, chunk.uniformPass[i], chunk.uniformLength[i], 0L, 0L,
                                chunk.uniformBufferId[i], chunk.uniformOffset[i], chunk.uniformGeneration[i],
                                resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                    } else {
                        consumer.accept(type, chunk.a[i], chunk.b[i], chunk.c[i], chunk.d[i],
                                chunk.e[i], chunk.f[i], chunk.g[i], resolve(chunk.ref0[i]), resolve(chunk.ref1[i]));
                    }
                }
                remaining -= count;
                if (remaining <= 0) break;
            }
        }

        private Object resolve(int referenceId) {
            return referenceId <= 0 || referenceId >= references.length ? null : references[referenceId];
        }
    }

    @FunctionalInterface
    public interface EventConsumer {
        void accept(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1);
    }

    private static final class Chunk {
        private final byte[] types = new byte[CHUNK_SIZE];
        private final long[] a = new long[CHUNK_SIZE];
        private final long[] b = new long[CHUNK_SIZE];
        private final long[] c = new long[CHUNK_SIZE];
        private final long[] d = new long[CHUNK_SIZE];
        private final long[] e = new long[CHUNK_SIZE];
        private final long[] f = new long[CHUNK_SIZE];
        private final long[] g = new long[CHUNK_SIZE];
        private final long[] drawPass = new long[CHUNK_SIZE];
        private final long[] drawPacked0 = new long[CHUNK_SIZE];
        private final long[] drawPacked1 = new long[CHUNK_SIZE];
        private final long[] drawPacked2 = new long[CHUNK_SIZE];
        private final long[] uniformPass = new long[CHUNK_SIZE];
        private final long[] uniformLength = new long[CHUNK_SIZE];
        private final long[] uniformBufferId = new long[CHUNK_SIZE];
        private final long[] uniformOffset = new long[CHUNK_SIZE];
        private final long[] uniformGeneration = new long[CHUNK_SIZE];
        private final int[] ref0 = new int[CHUNK_SIZE];
        private final int[] ref1 = new int[CHUNK_SIZE];
        private int size;
    }
}
