package top.ceroxe.mcvulkanrt.lighting;

/** Only an internal query suppresses inherited environmental light; gameplay queries are untouched. */
public final class IntrinsicLightProbe implements AutoCloseable {
    private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> false);
    private final boolean previous;
    private IntrinsicLightProbe() { previous = ACTIVE.get(); ACTIVE.set(true); }
    public static IntrinsicLightProbe open() { return new IntrinsicLightProbe(); }
    public static boolean active() { return ACTIVE.get(); }
    @Override public void close() { ACTIVE.set(previous); }
}
