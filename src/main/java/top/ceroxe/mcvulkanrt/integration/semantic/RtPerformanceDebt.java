package top.ceroxe.mcvulkanrt.integration.semantic;

/** Unclosed G6 performance risks that must remain visible through G12. */
public enum RtPerformanceDebt {
    APPLY_FULL_SCENE_REFERENCE_SCAN,
    ACCELERATION_ACTIVE_MAP_COPY,
    MESH_WRITE_REBUILDS_BLAS,
    FULL_TEXTURE_GENERATION_UPLOAD,
    NO_SPRITE_ANIMATION_INDIRECTION,
    NO_GENERIC_INSTANCE_PAYLOAD,
    CPU_DEFORM_UPLOAD_BLAS,
    NO_TRANSIENT_BATCH,
    TRANSFORM_REQUIRES_TLAS_UPDATE;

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
        return (1L << values().length) - 1L;
    }
}
