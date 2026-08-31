package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;

/**
 * Bounded reverse audit of the already-published package.  It never builds a
 * second event history; at most a fixed prefix of each payload is read to
 * prove that the lease can be consumed without changing production ordering.
 */
public final class SemanticFrameAudit {
    private static final int PAYLOAD_SAMPLE_BYTES = 64;
    private static final int INDEPENDENT_PREFIX_BYTES = 256;
    private static final long MAX_TOTAL_SAMPLE_BYTES = 1L << 20;

    private SemanticFrameAudit() {
    }

    public static Result audit(SemanticFramePackage packageValue) {
        if (packageValue == null) return new Result(false, 0L, 0L, 0L, "package is null");
        final long[] counters = {0L, 0L, 0L, 0L}; // events, readable leases, sampled bytes, full bytes
        final String[] failure = {null};
        final Set<Long> seenLeases = new HashSet<>();
        packageValue.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> {
            counters[0]++;
            inspect(type, ref0, counters, failure, seenLeases);
            inspect(type, ref1, counters, failure, seenLeases);
        });
        SemanticReplayOracle.Result oracle = SemanticReplayOracle.verify(packageValue);
        String auditFailure = failure[0] != null ? failure[0] : oracle.failure();
        boolean valid = packageValue.complete() && auditFailure == null && oracle.valid();
        return new Result(valid, counters[0], counters[2], counters[3], auditFailure);
    }

    private static void inspect(SemanticEventType eventType, Object ref, long[] counters, String[] failure,
            Set<Long> seenLeases) {
        if (ref instanceof SemanticCopyFacts copy) {
            inspect(eventType, copy.sourceLease(), counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticOwnedRange owned) {
            inspect(eventType, owned.lease(), counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticOwnedRangeSet set) {
            for (SemanticOwnedRange segment : set.segmentsView()) inspect(eventType, segment.lease(), counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticOwnershipBinding binding) {
            for (SemanticOwnedRange segment : binding.snapshot().segmentsView()) inspect(eventType, segment.lease(), counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticVertexBinding binding) {
            for (SemanticOwnedRange witness : binding.witnessesView()) inspect(eventType, witness.lease(), counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticTextureInput texture) {
            for (NativeReadLease lease : texture.leasesView()) inspect(eventType, lease, counters, failure, seenLeases);
            return;
        }
        if (ref instanceof SemanticTextureCopyFacts copy) {
            for (NativeReadLease lease : copy.sourceLeasesView()) inspect(eventType, lease, counters, failure, seenLeases);
            return;
        }
        if (ref instanceof NativeReadLease[] leases) {
            for (NativeReadLease lease : leases) inspect(eventType, lease, counters, failure, seenLeases);
            return;
        }
        if (!(ref instanceof NativeReadLease lease)) return;
        if (!seenLeases.add(lease.ownershipId())) return;
        counters[1]++;
        if (!lease.readable()) {
            if (failure[0] == null) failure[0] = eventType + ":" + lease.failureReason();
            return;
        }
        ByteBuffer bytes = lease.internalReadOnlyBuffer();
        int verified = Math.min(INDEPENDENT_PREFIX_BYTES, bytes.remaining());
        long expectedFingerprint = independentPrefixFingerprint(bytes, lease.length(), verified);
        if (expectedFingerprint != lease.contentFingerprint()) {
            if (failure[0] == null) failure[0] = eventType + ":owned payload fingerprint mismatch";
            return;
        }
        int sample = (int)Math.min(Math.min(PAYLOAD_SAMPLE_BYTES, bytes.remaining()),
                Math.max(0L, MAX_TOTAL_SAMPLE_BYTES - counters[2]));
        long checksum = lease.contentFingerprint();
        if (checksum == 0L && failure[0] == null) failure[0] = eventType + ":full payload witness unavailable";
        // Only the bounded prefix was read.  Reporting the actual bytes read
        // prevents a diagnostic log from claiming that a multi-gigabyte
        // payload was independently rescanned when it was not.
        counters[3] += verified;
        long sampledChecksum = 0L;
        int start = bytes.position();
        for (int i = 0; i < sample; i++) checksum = checksum * 31L + (bytes.get(start + i) & 0xffL);
        sampledChecksum ^= checksum;
        counters[2] += sample + (sampledChecksum & 1L);
    }

    /** Independent bounded byte walk; it intentionally does not call the lease's digest implementation. */
    private static long independentPrefixFingerprint(ByteBuffer source, long length, int prefixLength) {
        long value = 0x9E3779B97F4A7C15L ^ length;
        int limit = Math.min(prefixLength, source.remaining());
        int start = source.position();
        for (int index = 0; index < limit; index++) {
            value ^= (source.get(start + index) & 0xffL) + index * 0xBF58476D1CE4E5B9L;
            value = Long.rotateLeft(value, 13) * 0x94D049BB133111EBL;
        }
        return value == 0L ? 1L : value;
    }

    public record Result(boolean valid, long eventCount, long sampledBytes, long verifiedBytes, String failure) {
    }
}
