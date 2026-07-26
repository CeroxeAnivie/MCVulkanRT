package top.ceroxe.mcvulkanrt.integration.authority;

/** Stable G2 event identifiers. IDs are persisted in diagnostic snapshots. */
public enum McAuthorityEventType {
    CHUNK_ADD_HINT(1),
    CHUNK_REMOVED(2),
    CHUNK_PACKET_APPLIED(3),
    SECTION_EMPTINESS_HINT(4),
    BLOCK_STATE_CHANGED(5),
    BIOME_DATA_REPLACED(6),
    FULL_CHUNK_LIGHT_QUEUED(7),
    LIGHT_PACKET_QUEUED(8),
    LIGHT_DATA_APPLIED(9),
    LIGHT_COMMIT_BOUNDARY(10),
    SECTION_LIGHT_DIRTY(11),
    ENTITY_TRACKING_STARTED(12),
    ENTITY_TRACKING_ENDED(13),
    ENTITY_SECTION_CHANGED(14),
    BLOCK_ENTITY_ADDED(15),
    BLOCK_ENTITY_REMOVED(16),
    LEVEL_CHANGED(17),
    MODEL_RESOURCES_RELOADED(18),
    ENTITY_RENDERERS_RELOADED(19),
    BLOCK_ENTITY_RENDERERS_RELOADED(20),
    RENDER_CONFIG_INVALIDATED(21),
    FRAME_CAMERA(22),
    BLOCK_BREAKING_COMMAND(23),
    LEVEL_EVENT(24),
    PARTICLE_FACTORY_CREATED(25),
    FRAME_FOG(26),
    FRAME_LIGHTMAP_COLORS(27),
    FRAME_LIGHTMAP_EFFECTS(28),
    FRAME_SKY(29),
    FRAME_WEATHER(30),
    BLOCK_ENTITY_CONTENT_CHANGED(31);

    private static final McAuthorityEventType[] BY_ID = new McAuthorityEventType[values().length + 1];

    static {
        for (McAuthorityEventType type : values()) {
            BY_ID[type.id] = type;
        }
    }

    private final int id;

    McAuthorityEventType(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }

    public static int count() {
        return BY_ID.length - 1;
    }

    static McAuthorityEventType fromId(int id) {
        return id > 0 && id < BY_ID.length ? BY_ID[id] : null;
    }
}
