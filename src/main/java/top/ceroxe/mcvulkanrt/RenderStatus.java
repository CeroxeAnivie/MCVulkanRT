package top.ceroxe.mcvulkanrt;

public final class RenderStatus {
    public enum Mode { WAITING, ACTIVE, DISABLED, FALLBACK }
    public record Startup(long startedNanos, String activePso, long stageStartedNanos, int floor, int ceiling,
                          long resolvedComputePipelines) {
        /** A visual estimate within the current milestone. Native startup has no total work counter. */
        public double estimatedPercent(long now) {
            double seconds = Math.max(0, now - stageStartedNanos) / 1e9;
            return floor + (ceiling - floor - .1) * seconds / (seconds + 2);
        }
    }
    public record Snapshot(Mode mode, String detail, int sections, double milliseconds, Startup startup) {}
    private static volatile Snapshot current = new Snapshot(Mode.WAITING, "等待世界", 0, 0, null);
    private static volatile String demonstration;
    private RenderStatus() {}
    public static Snapshot current() { return current; }
    public static String demonstration() { return demonstration; }
    public static void demonstration(String message) { demonstration = message; }
    public static void waiting(String detail) { current = new Snapshot(Mode.WAITING, detail, 0, 0, null); }
    public static void starting(String detail, String activePso, long startedNanos, int floor, int ceiling,
                                long resolvedComputePipelines) {
        var previous = current;
        var startup = previous.startup();
        boolean sameSession = startup != null && startup.startedNanos() == startedNanos;
        if (sameSession && startup.floor() > floor) return;
        boolean sameStage = sameSession && startup.floor() == floor;
        if (sameSession) resolvedComputePipelines = Math.max(resolvedComputePipelines, startup.resolvedComputePipelines());
        if (sameStage && startup.activePso().equals(activePso) && previous.detail().equals(detail)
                && startup.resolvedComputePipelines() == resolvedComputePipelines) return;
        long stageStarted = sameStage ? startup.stageStartedNanos() : System.nanoTime();
        current = new Snapshot(Mode.WAITING, detail, 0, 0,
                new Startup(startedNanos, activePso, stageStarted, floor, ceiling, resolvedComputePipelines));
    }
    public static void disabled() { current = new Snapshot(Mode.DISABLED, "已禁用", 0, 0, null); }
    public static void failed() { current = new Snapshot(Mode.FALLBACK, "故障回退，详见日志", 0, 0, null); }
    public static void active(int sections, double milliseconds) {
        current = new Snapshot(Mode.ACTIVE, "接管成功", sections, milliseconds, null);
    }
}
