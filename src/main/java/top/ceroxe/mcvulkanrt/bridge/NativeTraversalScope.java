package top.ceroxe.mcvulkanrt.bridge;

/** Restrict the pinned native adapter to calls made by this renderer on the owning thread. */
public final class NativeTraversalScope implements AutoCloseable {
    private static final ThreadLocal<Boolean> ACTIVE=ThreadLocal.withInitial(()->false);
    private static volatile long encoded;
    private final boolean previous;
    private NativeTraversalScope() { previous=ACTIVE.get(); ACTIVE.set(true); }
    public static NativeTraversalScope open() { return new NativeTraversalScope(); }
    public static boolean active() { return ACTIVE.get(); }
    public static void encoded() { encoded++; }
    public static long encodedInstances() { return encoded; }
    @Override public void close() { ACTIVE.set(previous); }
}
