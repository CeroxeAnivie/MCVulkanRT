package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Frame-local post-process membership linked to the persistent entity generation by ID. */
final class RtEntityOutlinePayloadBuffer {
    private static final int CAPACITY = RtTransientKind.ENTITY_OUTLINE.maximumPerFrame();
    private final int[] entityIds = new int[CAPACITY];
    private final int[] colors = new int[CAPACITY];
    private int size;

    void clear() { size = 0; }

    boolean add(int entityId, int color) {
        if (size == CAPACITY) return false;
        if (entityId < 0 || color == 0) throw new IllegalArgumentException("invalid entity outline");
        entityIds[size] = entityId;
        colors[size] = color;
        size++;
        return true;
    }

    int size() { return size; }
    RtEntityOutlineSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtEntityOutlineSnapshot(entityIds[index], colors[index]);
    }
    long payloadBytes() { return size * 2L * Integer.BYTES; }
}
