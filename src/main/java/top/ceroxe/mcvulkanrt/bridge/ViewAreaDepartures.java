package top.ceroxe.mcvulkanrt.bridge;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongFunction;

/** Pairs a published slot's native move with the first complete result at its former position. */
public final class ViewAreaDepartures {
    enum Slot { ABSENT, INCOMPLETE, COMPLETE }

    public static final class Ticket {
        private final WeakReference<?> chunk;
        private final long destination;
        private boolean announced;
        private boolean returned;
        private volatile boolean pending = true;

        private Ticket(Object chunk,long destination) {
            this.chunk = new WeakReference<>(chunk);
            this.destination = destination;
        }
        public long destination() { return destination; }
        public boolean pending() { return pending; }
        public boolean returned() { return returned; }
    }

    private static final int MAX_SECTIONS = 256;
    private final Map<Long, Ticket> tracked = new HashMap<>();

    synchronized void moving(long node,long destination,Object publishedChunk,Object loadedChunk) {
        if (publishedChunk == null || publishedChunk != loadedChunk || tracked.size() >= MAX_SECTIONS) return;
        tracked.computeIfAbsent(node, ignored -> new Ticket(publishedChunk,destination));
    }

    synchronized void invalidate(long node) {
        var old = tracked.remove(node);
        if (old != null) old.pending = false;
    }

    synchronized Map<Long, Ticket> advance(LongFunction<?> loadedChunk, LongFunction<Slot> slotAt) {
        Map<Long, Ticket> changes = null;
        for (var it = tracked.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            long node = entry.getKey();
            var ticket = entry.getValue();
            var chunk = ticket.chunk.get();
            var slot = slotAt.apply(node);
            boolean valid = chunk != null && chunk == loadedChunk.apply(node);
            boolean leave = valid && !ticket.announced && slot == Slot.ABSENT;
            boolean wake = valid && ticket.announced && slot == Slot.COMPLETE;
            if (leave || wake) {
                if (changes == null) changes = new HashMap<>();
                changes.put(node, ticket);
            }
            if (!valid || wake || (!ticket.announced && !leave)) {
                ticket.returned = wake;
                ticket.pending = false;
                it.remove();
            }
            ticket.announced = true;
        }
        return changes == null ? Map.of() : Map.copyOf(changes);
    }

    synchronized void clear() {
        tracked.values().forEach(ticket -> ticket.pending = false);
        tracked.clear();
    }
}
