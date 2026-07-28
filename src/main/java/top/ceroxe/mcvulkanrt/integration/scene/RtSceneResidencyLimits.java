package top.ceroxe.mcvulkanrt.integration.scene;

/**
 * Shared G7/G8 Section-mesh residency limits.
 *
 * <p>The soft limits leave room for every result that can already be owned by the bounded G7
 * compiler and G8 assembler when admission closes. The hard limits are enforced again at exact
 * Provider acceptance, so an accounting divergence fails before the host ledger can exceed its
 * declared bound.</p>
 */
public final class RtSceneResidencyLimits {
    public static final long HARD_RETAINED_MESH_BYTES = 1L << 30;
    public static final long SOFT_RETAINED_MESH_BYTES =
            HARD_RETAINED_MESH_BYTES - (64L << 20);

    public static final int HARD_RESIDENT_MESHES = 1 << 13;
    // 1024 queued G8 results + one 256-result prepared/in-flight batch + 128 G7 slots.
    public static final int SOFT_RESIDENT_MESHES = HARD_RESIDENT_MESHES - 1_408;
    public static final int MAX_CONCURRENT_EVICTIONS = 256;
    public static final int MAX_RETIREMENT_POLLS_PER_MAINTENANCE = 64;

    private RtSceneResidencyLimits() {
    }
}
