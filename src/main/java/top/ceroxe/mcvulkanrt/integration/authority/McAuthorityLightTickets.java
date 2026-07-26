package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;

import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Binds a packet's enqueue observation to the exact Runnable that applies its light data.
 *
 * <p>The packet callback and Fabric Chunk-load callback run on the same client thread. A
 * thread-local primitive context lets both observers name one ticket without retaining the
 * packet, light-data object, Level, or Runnable beyond the enclosing packet method. The wrapper
 * emits {@code LIGHT_DATA_APPLIED} only after the complete vanilla Runnable returns, so a thrown
 * apply/enable operation can never manufacture STAGED evidence.</p>
 */
public final class McAuthorityLightTickets {
    public static final int FLAG_FULL_CHUNK = 1;
    public static final int FLAG_MASK_OVERFLOW = 1 << 1;

    private static final int CONTEXT_NONE = 0;
    private static final int CONTEXT_FULL = 1;
    private static final int CONTEXT_INCREMENTAL = 2;
    private static final AtomicLong NEXT_TICKET = new AtomicLong(1L);
    private static final ThreadLocal<Context> CURRENT = ThreadLocal.withInitial(Context::new);

    private McAuthorityLightTickets() {
    }

    public static void beginFullChunk(
            int chunkX,
            int chunkZ,
            ClientboundLightUpdatePacketData data,
            int minimumLightSection
    ) {
        begin(CONTEXT_FULL, chunkX, chunkZ, data, minimumLightSection);
    }

    public static void beginIncremental(
            int chunkX,
            int chunkZ,
            ClientboundLightUpdatePacketData data,
            int minimumLightSection
    ) {
        begin(CONTEXT_INCREMENTAL, chunkX, chunkZ, data, minimumLightSection);
    }

    /** Returns the active full-packet ticket to the synchronous Fabric Chunk-load callback. */
    public static long currentFullChunkTicket(long chunkKey) {
        Context context = CURRENT.get();
        return context.kind == CONTEXT_FULL && context.chunkKey == chunkKey
                ? context.ticket
                : McAuthorityObservers.UNUSED;
    }

    public static Runnable wrapFullChunk(Runnable delegate) {
        return wrap(delegate, CONTEXT_FULL, McAuthorityEventType.FULL_CHUNK_LIGHT_QUEUED);
    }

    public static Runnable wrapIncremental(Runnable delegate) {
        return wrap(delegate, CONTEXT_INCREMENTAL, McAuthorityEventType.LIGHT_PACKET_QUEUED);
    }

    public static void end() {
        CURRENT.get().clear();
    }

    private static void begin(
            int kind,
            int chunkX,
            int chunkZ,
            ClientboundLightUpdatePacketData data,
            int minimumLightSection
    ) {
        Objects.requireNonNull(data, "data");
        Context context = CURRENT.get();
        if (context.kind != CONTEXT_NONE) {
            // Packet handling is not reentrant. Preserve a permanent observable failure if that
            // invariant changes instead of allowing the nested packet to inherit another ticket.
            McAuthorityObservers.markInstallationFailure();
            context.clear();
            return;
        }
        long ticket = allocateTicket();
        if (ticket <= 0L) {
            McAuthorityObservers.markInstallationFailure();
            context.clear();
            return;
        }
        context.kind = kind;
        context.ticket = ticket;
        context.chunkKey = ChunkPos.pack(chunkX, chunkZ);
        context.minimumLightSection = minimumLightSection;
        Mask mask = unionMask(data);
        context.sectionMask = mask.bits;
        context.maskOverflow = mask.overflow;
    }

    private static long allocateTicket() {
        while (true) {
            long current = NEXT_TICKET.getAcquire();
            if (current <= 0L || current == Long.MAX_VALUE) return 0L;
            if (NEXT_TICKET.compareAndSet(current, current + 1L)) return current;
        }
    }

    private static Runnable wrap(
            Runnable delegate,
            int expectedKind,
            McAuthorityEventType queuedType
    ) {
        Objects.requireNonNull(delegate, "delegate");
        Context context = CURRENT.get();
        if (context.kind != expectedKind || context.ticket <= 0L) {
            McAuthorityObservers.markInstallationFailure();
            return delegate;
        }
        long ticket = context.ticket;
        long chunkKey = context.chunkKey;
        int minimumLightSection = context.minimumLightSection;
        long sectionMask = context.sectionMask;
        int flags = (expectedKind == CONTEXT_FULL ? FLAG_FULL_CHUNK : 0)
                | (context.maskOverflow ? FLAG_MASK_OVERFLOW : 0);
        emit(queuedType, flags, chunkKey, ticket, minimumLightSection, sectionMask);
        return () -> {
            delegate.run();
            emit(
                    McAuthorityEventType.LIGHT_DATA_APPLIED,
                    flags,
                    chunkKey,
                    ticket,
                    minimumLightSection,
                    sectionMask
            );
        };
    }

    private static void emit(
            McAuthorityEventType type,
            int flags,
            long chunkKey,
            long ticket,
            long minimumLightSection,
            long sectionMask
    ) {
        McAuthorityObservers.emit(
                type,
                flags,
                chunkKey,
                ticket,
                minimumLightSection,
                sectionMask,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }

    private static Mask unionMask(ClientboundLightUpdatePacketData data) {
        BitSet union = (BitSet) data.getSkyYMask().clone();
        union.or(data.getEmptySkyYMask());
        union.or(data.getBlockYMask());
        union.or(data.getEmptyBlockYMask());
        boolean overflow = union.length() > Long.SIZE;
        long bits = 0L;
        for (int index = union.nextSetBit(0); index >= 0 && index < Long.SIZE;
             index = union.nextSetBit(index + 1)) {
            bits |= 1L << index;
        }
        return new Mask(bits, overflow);
    }

    private record Mask(long bits, boolean overflow) {
    }

    private static final class Context {
        int kind;
        long ticket;
        long chunkKey;
        int minimumLightSection;
        long sectionMask;
        boolean maskOverflow;

        void clear() {
            kind = CONTEXT_NONE;
            ticket = 0L;
            chunkKey = 0L;
            minimumLightSection = 0;
            sectionMask = 0L;
            maskOverflow = false;
        }
    }
}
