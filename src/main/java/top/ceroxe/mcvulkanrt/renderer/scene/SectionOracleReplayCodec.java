package top.ceroxe.mcvulkanrt.renderer.scene;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Versioned binary transport for runtime dynamic-oracle evidence. */
public final class SectionOracleReplayCodec {
    private static final int MAGIC = 0x4D434F52; // MCOR
    private static final int MAX_EVENTS = 4_096;
    private static final int MAX_UPDATES_PER_EVENT = 1_024;

    private SectionOracleReplayCodec() {
    }

    public static void write(SectionOracleReplayBundle bundle, OutputStream output) throws IOException {
        Objects.requireNonNull(bundle, "bundle");
        Objects.requireNonNull(output, "output");
        DataOutputStream data = new DataOutputStream(output);
        if (bundle.events().size() > MAX_EVENTS) {
            throw new IOException("event count outside allowed range: " + bundle.events().size());
        }
        data.writeInt(MAGIC);
        data.writeInt(bundle.formatVersion());
        data.writeLong(bundle.sessionId());
        data.writeLong(bundle.droppedTracePairs());
        data.writeLong(bundle.droppedEvents());
        data.writeInt(bundle.events().size());
        for (SectionOracleReplay.Event event : bundle.events()) {
            if (event.updates().size() > MAX_UPDATES_PER_EVENT) {
                throw new IOException("section update count outside allowed range: " + event.updates().size());
            }
            data.writeByte(event.kind().ordinal());
            data.writeLong(event.tlasRevision());
            data.writeBoolean(event.presentationAccepted());
            if (event.removedSections().size() > MAX_UPDATES_PER_EVENT) {
                throw new IOException("removed section count outside allowed range: " + event.removedSections().size());
            }
            data.writeInt(event.removedSections().size());
            for (SectionKey key : event.removedSections()) {
                data.writeInt(key.x());
                data.writeInt(key.y());
                data.writeInt(key.z());
            }
            data.writeInt(event.updates().size());
            for (SectionOracleReplay.SectionUpdate update : event.updates()) {
                data.writeInt(update.key().x());
                data.writeInt(update.key().y());
                data.writeInt(update.key().z());
                data.writeBoolean(update.changed());
                data.writeLong(update.contentRevision());
                data.writeLong(update.blasGeneration());
                data.writeLong(update.boundTlasRevision());
                SectionRenderTraceCodec.write(update.vanilla(), data);
                SectionRenderTraceCodec.write(update.rt(), data);
            }
        }
        data.flush();
    }

    public static SectionOracleReplayBundle read(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        DataInputStream data = new DataInputStream(input);
        if (data.readInt() != MAGIC) {
            throw new IOException("not an MCVulkanRT oracle replay bundle");
        }
        int formatVersion = data.readInt();
        long sessionId = data.readLong();
        long droppedTracePairs = data.readLong();
        long droppedEvents = data.readLong();
        int eventCount = boundedCount(data.readInt(), MAX_EVENTS, "event");
        SectionOracleReplay.EventKind[] kinds = SectionOracleReplay.EventKind.values();
        List<SectionOracleReplay.Event> events = new ArrayList<>(eventCount);
        for (int eventIndex = 0; eventIndex < eventCount; eventIndex++) {
            int kindOrdinal = data.readUnsignedByte();
            if (kindOrdinal >= kinds.length) {
                throw new IOException("unknown oracle replay event kind: " + kindOrdinal);
            }
            long tlasRevision = data.readLong();
            boolean presentationAccepted = data.readBoolean();
            int removedCount = boundedCount(data.readInt(), MAX_UPDATES_PER_EVENT, "removed section");
            List<SectionKey> removedSections = new ArrayList<>(removedCount);
            for (int removedIndex = 0; removedIndex < removedCount; removedIndex++) {
                removedSections.add(new SectionKey(data.readInt(), data.readInt(), data.readInt()));
            }
            int updateCount = boundedCount(data.readInt(), MAX_UPDATES_PER_EVENT, "section update");
            List<SectionOracleReplay.SectionUpdate> updates = new ArrayList<>(updateCount);
            for (int updateIndex = 0; updateIndex < updateCount; updateIndex++) {
                SectionKey key = new SectionKey(data.readInt(), data.readInt(), data.readInt());
                boolean changed = data.readBoolean();
                long contentRevision = data.readLong();
                long blasGeneration = data.readLong();
                long boundTlasRevision = data.readLong();
                SectionRenderTrace vanilla = SectionRenderTraceCodec.read(data);
                SectionRenderTrace rt = SectionRenderTraceCodec.read(data);
                updates.add(new SectionOracleReplay.SectionUpdate(
                        key, changed, contentRevision, blasGeneration, boundTlasRevision, vanilla, rt
                ));
            }
            events.add(new SectionOracleReplay.Event(
                    kinds[kindOrdinal], removedSections, updates, tlasRevision, presentationAccepted
            ));
        }
        try {
            return new SectionOracleReplayBundle(
                    formatVersion, sessionId, droppedTracePairs, droppedEvents, events
            );
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid oracle replay bundle", invalid);
        }
    }

    private static int boundedCount(int count, int maximum, String label) throws IOException {
        if (count < 0 || count > maximum) {
            throw new IOException(label + " count outside allowed range: " + count);
        }
        return count;
    }
}
