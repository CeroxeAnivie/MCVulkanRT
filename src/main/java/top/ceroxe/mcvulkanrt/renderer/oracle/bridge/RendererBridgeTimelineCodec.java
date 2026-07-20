package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Versioned and bounded binary transport for {@link RendererBridgeTimeline}. */
public final class RendererBridgeTimelineCodec {
    private static final int MAGIC = 0x4D434252; // MCBR
    private static final int MAX_EVENTS = 131_072;
    private static final int MAX_ATTRIBUTES = 64;
    private static final int MAX_EVIDENCE_PER_EVENT = 32;
    private static final int MAX_STRING_BYTES = 16 * 1024;

    private RendererBridgeTimelineCodec() {
    }

    public static void write(RendererBridgeTimeline timeline, OutputStream output) throws IOException {
        Objects.requireNonNull(timeline, "timeline");
        DataOutputStream data = new DataOutputStream(Objects.requireNonNull(output, "output"));
        if (timeline.events().size() > MAX_EVENTS) {
            throw new IOException("bridge event count exceeds transport limit: " + timeline.events().size());
        }
        data.writeInt(MAGIC);
        data.writeInt(timeline.formatVersion());
        writeString(data, timeline.sessionId());
        writeString(data, timeline.baselineSha256());
        data.writeLong(timeline.droppedEvents());
        data.writeInt(timeline.events().size());
        for (RendererBridgeTimeline.Event event : timeline.events()) {
            data.writeLong(event.sequence());
            data.writeLong(event.frameSequence());
            data.writeLong(event.contentRevision());
            data.writeLong(event.generation());
            data.writeByte(event.domain().ordinal());
            writeString(data, event.scenarioId());
            data.writeByte(event.stage().ordinal());
            writeString(data, event.ownerKey());
            data.writeInt(event.attributes().size());
            for (Map.Entry<String, String> attribute : event.attributes().entrySet()) {
                writeString(data, attribute.getKey());
                writeString(data, attribute.getValue());
            }
            data.writeInt(event.evidence().size());
            for (RendererBridgeTimeline.EvidenceRef reference : event.evidence()) {
                data.writeByte(reference.kind().ordinal());
                writeString(data, reference.codec());
                data.writeInt(reference.codecVersion());
                data.writeLong(reference.byteLength());
                writeString(data, reference.sha256());
                writeString(data, reference.relativePath());
            }
        }
        data.flush();
    }

    public static RendererBridgeTimeline read(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(Objects.requireNonNull(input, "input"));
        try {
            if (data.readInt() != MAGIC) {
                throw new IOException("not an MCVulkanRT renderer bridge timeline");
            }
            int formatVersion = data.readInt();
            String sessionId = readString(data);
            String baselineSha256 = readString(data);
            long droppedEvents = data.readLong();
            int eventCount = boundedCount(data.readInt(), MAX_EVENTS, "event");
            List<RendererBridgeTimeline.Event> events = new ArrayList<>(eventCount);
            for (int index = 0; index < eventCount; index++) {
                long sequence = data.readLong();
                long frameSequence = data.readLong();
                long contentRevision = data.readLong();
                long generation = data.readLong();
                RendererBridgeManifest.Domain domain = readEnum(
                        data.readUnsignedByte(), RendererBridgeManifest.Domain.values(), "domain");
                String scenarioId = readString(data);
                RendererBridgeManifest.Stage stage = readEnum(
                        data.readUnsignedByte(), RendererBridgeManifest.Stage.values(), "stage");
                String ownerKey = readString(data);
                int attributeCount = boundedCount(data.readInt(), MAX_ATTRIBUTES, "attribute");
                Map<String, String> attributes = new LinkedHashMap<>(attributeCount);
                for (int attribute = 0; attribute < attributeCount; attribute++) {
                    String key = readString(data);
                    String value = readString(data);
                    if (attributes.putIfAbsent(key, value) != null) {
                        throw new IOException("duplicate bridge event attribute: " + key);
                    }
                }
                int evidenceCount = boundedCount(
                        data.readInt(), MAX_EVIDENCE_PER_EVENT, "evidence reference");
                List<RendererBridgeTimeline.EvidenceRef> evidence = new ArrayList<>(evidenceCount);
                for (int item = 0; item < evidenceCount; item++) {
                    RendererBridgeManifest.ArtifactKind kind = readEnum(
                            data.readUnsignedByte(), RendererBridgeManifest.ArtifactKind.values(),
                            "artifact kind");
                    evidence.add(new RendererBridgeTimeline.EvidenceRef(
                            kind,
                            readString(data),
                            data.readInt(),
                            data.readLong(),
                            readString(data),
                            readString(data)
                    ));
                }
                events.add(new RendererBridgeTimeline.Event(
                        sequence,
                        frameSequence,
                        contentRevision,
                        generation,
                        domain,
                        scenarioId,
                        stage,
                        ownerKey,
                        attributes,
                        evidence
                ));
            }
            RendererBridgeTimeline timeline = new RendererBridgeTimeline(
                    formatVersion, sessionId, baselineSha256, droppedEvents, events);
            if (data.read() != -1) {
                throw new IOException("renderer bridge timeline contains trailing bytes");
            }
            return timeline;
        } catch (EOFException truncated) {
            throw new IOException("truncated renderer bridge timeline", truncated);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid renderer bridge timeline", invalid);
        }
    }

    private static void writeString(DataOutputStream data, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_STRING_BYTES) {
            throw new IOException("bridge string exceeds UTF-8 transport limit");
        }
        data.writeInt(encoded.length);
        data.write(encoded);
    }

    private static String readString(DataInputStream data) throws IOException {
        int length = boundedCount(data.readInt(), MAX_STRING_BYTES, "UTF-8 byte");
        byte[] encoded = new byte[length];
        data.readFully(encoded);
        try {
            // Replacement characters would turn corrupt evidence identity into valid-looking data.
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(encoded))
                    .toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("bridge string is not valid UTF-8", invalid);
        }
    }

    private static int boundedCount(int value, int maximum, String name) throws IOException {
        if (value < 0 || value > maximum) {
            throw new IOException(name + " count outside allowed range: " + value);
        }
        return value;
    }

    private static <E extends Enum<E>> E readEnum(int ordinal, E[] values, String name) throws IOException {
        if (ordinal < 0 || ordinal >= values.length) {
            throw new IOException(name + " ordinal outside allowed range: " + ordinal);
        }
        return values[ordinal];
    }
}
