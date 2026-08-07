package top.ceroxe.mcvulkanrt.integration.semantic;

/** Unclosed G6 performance risks that must remain visible through G12. */
public enum RtPerformanceDebt {
    PROVIDER_SCENE_APPLY_UNMEASURED,
    PROVIDER_ACCELERATION_UPDATE_UNMEASURED,
    PROVIDER_MESH_UPDATE_UNMEASURED,
    FULL_TEXTURE_GENERATION_UPLOAD,
    NO_SPRITE_ANIMATION_INDIRECTION,
    NO_GENERIC_INSTANCE_PAYLOAD,
    CPU_DEFORM_UPLOAD_BLAS,
    NO_TRANSIENT_BATCH,
    TRANSFORM_REQUIRES_TLAS_UPDATE;

    private static final long KNOWN_MASK = (1L << values().length) - 1L;

    public long bit() {
        return 1L << ordinal();
    }

    public static long mask(RtPerformanceDebt... debts) {
        long result = 0L;
        for (RtPerformanceDebt debt : debts) {
            if (debt == null) throw new NullPointerException("debt");
            result |= debt.bit();
        }
        return result;
    }

    static long knownMask() {
        return KNOWN_MASK;
    }
}
