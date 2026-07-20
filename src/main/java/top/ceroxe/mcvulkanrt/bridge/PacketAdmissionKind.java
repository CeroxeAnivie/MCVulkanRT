package top.ceroxe.mcvulkanrt.bridge;

/** Packet-generation relation at the foreground admission boundary. */
enum PacketAdmissionKind {
    FRESH,
    DUPLICATE,
    MISSING
}
