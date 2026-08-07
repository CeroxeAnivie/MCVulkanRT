package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Reused primitive-only staging state; failed validation is never copied into public evidence. */
final class RtTransientHostPreparationScratch {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    int payloads;
    int quads;
    int vertices;
    long bytes;
    long fingerprint;

    void reset(long resourceGeneration, long kindMask) {
        payloads = 0;
        quads = 0;
        vertices = 0;
        bytes = 0L;
        fingerprint = FNV_OFFSET;
        mix(resourceGeneration);
        mix(kindMask);
    }

    void addPayloads(int amount) { payloads = Math.addExact(payloads, amount); }
    void addQuads(int amount) { quads = Math.addExact(quads, amount); }
    void addVertices(int amount) { vertices = Math.addExact(vertices, amount); }
    void addBytes(long amount) { bytes = Math.addExact(bytes, amount); }

    void mix(boolean value) { mix(value ? 1 : 0); }
    void mix(float value) { mix(Float.floatToRawIntBits(value)); }
    void mix(int value) { mix(Integer.toUnsignedLong(value)); }

    void mix(long value) {
        fingerprint = (fingerprint ^ value) * FNV_PRIME;
        fingerprint = (fingerprint ^ (value >>> 32)) * FNV_PRIME;
    }
}
