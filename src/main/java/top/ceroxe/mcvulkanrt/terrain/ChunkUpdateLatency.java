package top.ceroxe.mcvulkanrt.terrain;

public enum ChunkUpdateLatency {
    VANILLA(0, "vanilla"),
    DEFERRED(1, "deferred"),
    IMMEDIATE(2, "immediate"),
    SOON(3, "soon");

    private final int id;
    private final String key;

    ChunkUpdateLatency(int id, String key) {
        this.id = id;
        this.key = key;
    }

    public int id() { return id; }
    public String key() { return key; }

    public boolean hasFrameDeadline() {
        return this == IMMEDIATE || this == SOON;
    }

    public static ChunkUpdateLatency fromId(int id) {
        return switch (id) {
            case 1 -> DEFERRED;
            case 2 -> IMMEDIATE;
            case 3 -> SOON;
            default -> VANILLA;
        };
    }
}
