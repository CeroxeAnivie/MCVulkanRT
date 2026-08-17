package top.ceroxe.mcvulkanrt.semantic;

final class SemanticFrameTraceFormat {
    static final long MAGIC = 0x4D43565254534D31L;
    static final int VERSION = 1;
    static final int SUBMISSION_RECORD = 1;
    static final int TERMINAL_RECORD = 2;
    static final int FOOTER_RECORD = 127;
    static final int HEADER_BYTES = Long.BYTES + Integer.BYTES + Long.BYTES;
    static final int SUBMISSION_BYTES = Byte.BYTES + Long.BYTES * 4 + Integer.BYTES * 4;
    static final int TERMINAL_BYTES = Byte.BYTES + Long.BYTES * 3 + Integer.BYTES;
    static final int FOOTER_BYTES = Byte.BYTES + Long.BYTES * 5;
    static final long FINGERPRINT_SEED = 0x510E527FADE682D1L;

    private SemanticFrameTraceFormat() {
    }

    static long submissionFingerprint(long submitIndex, long commandCount, long semanticFingerprint,
            int retainedResources, int presentationCount, long presentedResource, int width, int height) {
        long result = mix(FINGERPRINT_SEED, submitIndex);
        result = mix(result, commandCount);
        result = mix(result, semanticFingerprint);
        result = mix(result, retainedResources);
        result = mix(result, presentationCount);
        result = mix(result, presentedResource);
        result = mix(result, width);
        return mix(result, height);
    }

    static long terminalFingerprint(long commandCount, long semanticFingerprint, long commandKinds,
            int invalidatedResources) {
        long result = mix(FINGERPRINT_SEED, commandCount);
        result = mix(result, semanticFingerprint);
        result = mix(result, commandKinds);
        return mix(result, invalidatedResources);
    }

    static long mix(long current, long value) {
        long mixed = current ^ (value + 0x9E3779B97F4A7C15L + (current << 6) + (current >>> 2));
        mixed ^= mixed >>> 30;
        mixed *= 0xBF58476D1CE4E5B9L;
        mixed ^= mixed >>> 27;
        mixed *= 0x94D049BB133111EBL;
        return mixed ^ (mixed >>> 31);
    }
}
