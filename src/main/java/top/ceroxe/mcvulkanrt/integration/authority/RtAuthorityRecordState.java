package top.ceroxe.mcvulkanrt.integration.authority;

/** Host-owned membership state. GPU retirement remains a Provider responsibility. */
public enum RtAuthorityRecordState {
    ACTIVE,
    RETIRING,
    TOMBSTONE
}
