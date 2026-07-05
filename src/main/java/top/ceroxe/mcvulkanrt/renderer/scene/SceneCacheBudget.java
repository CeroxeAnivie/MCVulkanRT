package top.ceroxe.mcvulkanrt.renderer.scene;

/**
 * renderer-owned CPU staging cache 的第一版容量预算。
 *
 * <p>这里故意只做预算与诊断，不做自动驱逐。当前还没有可视化渲染验证，随意驱逐
 * section 会把 correctness 问题藏成偶发缺面；真正的 eviction 必须等 BLAS/TLAS
 * 生命周期和可见性规则明确后再接入。</p>
 */
public record SceneCacheBudget(
        long materialBytes,
        long geometryBytes,
        long meshBytes
) {
    private static final long MEBIBYTE = 1024L * 1024L;

    public static final SceneCacheBudget DEFAULT = new SceneCacheBudget(
            64L * MEBIBYTE,
            256L * MEBIBYTE,
            512L * MEBIBYTE
    );

    public SceneCacheBudget {
        requirePositive(materialBytes, "materialBytes");
        requirePositive(geometryBytes, "geometryBytes");
        requirePositive(meshBytes, "meshBytes");
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0L) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }
}
