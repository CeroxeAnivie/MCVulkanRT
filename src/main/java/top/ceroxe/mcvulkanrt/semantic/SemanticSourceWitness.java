package top.ceroxe.mcvulkanrt.semantic;

/**
 * Independent bounded recorder witness. It is emitted only in high
 * observation packages and is compared against a fresh package replay digest.
 */
public record SemanticSourceWitness(long eventCount, long drawCount, long attachmentCount, long digest) {
    public boolean complete() {
        return eventCount > 0L && drawCount >= 0L && attachmentCount >= 0L && digest != 0L;
    }

    public static final class Recorder {
        private long eventCount;
        private long drawCount;
        private long attachmentCount;
        private long digest = 0xD6E8FEB86659FD93L;

        public void record(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1) {
            // SOURCE_WITNESS and the terminal SUBMIT are protocol markers,
            // not source facts.  The independent oracle computes its digest
            // over the same prefix, so neither marker may affect count or
            // parameter digest.
            if (type == SemanticEventType.SOURCE_WITNESS || type == SemanticEventType.SUBMIT) return;
            eventCount++;
            if (type == SemanticEventType.DIRECT_DRAW || type == SemanticEventType.MULTI_DRAW
                    || type == SemanticEventType.INDIRECT_DRAW) drawCount += Math.max(1L, d > 0L ? d : b > 0L ? b : 1L);
            if (type == SemanticEventType.ATTACHMENT_CHECKPOINT) attachmentCount++;
            digest = mix(digest ^ type.ordinal());
            digest = mix(digest ^ a);
            digest = mix(digest ^ b);
            digest = mix(digest ^ c);
            digest = mix(digest ^ d);
            digest = mix(digest ^ e);
            digest = mix(digest ^ f);
            digest = mix(digest ^ g);
            digest = mix(digest ^ refHash(ref0));
            digest = mix(digest ^ refHash(ref1));
        }

        public SemanticSourceWitness snapshot() {
            return new SemanticSourceWitness(eventCount, drawCount, attachmentCount, digest);
        }

        private static long refHash(Object ref) {
            if (ref == null) return 0L;
            if (ref instanceof SemanticOwnedRange range) return range.stableHash();
            if (ref instanceof SemanticOwnedRangeSet set) return set.stableHash();
            if (ref instanceof SemanticOwnershipBinding binding) return binding.stableHash();
            if (ref instanceof SemanticDeferredUniform deferred) return deferred.stableHash();
            if (ref instanceof SemanticVertexBinding binding) return binding.stableHash();
            if (ref instanceof SemanticTextureInput texture) return texture.stableHash();
            if (ref instanceof SemanticTextureDescription texture) return texture.stableHash();
            if (ref instanceof SemanticRenderPassFacts pass) return pass.stableHash();
            if (ref instanceof SemanticAttachmentFacts attachment) return attachment.stableHash();
            if (ref instanceof SemanticMultiDrawPayload multi) return multi.stableHash();
            if (ref instanceof SemanticBufferRange range) return range.stableHash();
            if (ref instanceof SemanticCopyFacts copy) return copy.stableHash();
            if (ref instanceof SemanticTextureCopyFacts copy) return copy.stableHash();
            if (ref instanceof SemanticTextureWriteFacts write) return write.stableHash();
            if (ref instanceof SemanticScissorFacts scissor) return scissor.stableHash();
            if (ref instanceof SemanticPipelineFacts pipeline) return pipeline.stableHash();
            if (ref instanceof SemanticPipelineBindingFacts binding) return binding.stableHash();
            if (ref instanceof SemanticColorTarget color) return color.stableHash();
            if (ref instanceof SemanticShaderInterface shader) return shader.stableHash();
            if (ref instanceof SemanticViewState view) return view.stableHash();
            if (ref instanceof SemanticEnvironmentState environment) return environment.stableHash();
            // The witness is recorded on the capture thread. It must never
            // walk an entire mapped/owned payload: that would turn high
            // observation into a second render-thread copy/scan path. The
            // lease digest below is immutable for read-through mappings and
            // is independently checked for readability/content by the worker.
            if (ref instanceof NativeReadLease lease) return leaseDigest(lease);
            if (ref instanceof NativeReadLease[] leases) {
                long value = leases.length;
                for (NativeReadLease lease : leases) value = mix(value ^ refHash(lease));
                return value;
            }
            if (ref instanceof long[] values) {
                long value = values.length;
                for (long entry : values) value = mix(value ^ entry);
                return value;
            }
            return ref.hashCode();
        }

        /**
         * Read-through bytes may be promoted while a queued package is
         * waiting for the worker.  Their ownership identity is immutable; the
         * independent oracle separately proves readability and byte ranges.
         */
        private static long leaseDigest(NativeReadLease lease) {
            // Storage kind is an implementation detail. A worker may
            // stabilize READ_THROUGH into OWNED_COPY after this witness was
            // recorded; the semantic identity must remain unchanged.
            return mix(lease.ownershipId() ^ lease.length());
        }

        private static long mix(long value) {
            value ^= value >>> 30;
            value *= 0xBF58476D1CE4E5B9L;
            value ^= value >>> 27;
            value *= 0x94D049BB133111EBL;
            return value ^ value >>> 31;
        }
    }
}
