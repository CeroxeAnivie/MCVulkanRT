package top.ceroxe.mcvulkanrt;

public final class RenderStatus {
    public enum Mode { WAITING, ACTIVE, DISABLED, FALLBACK }
    public record Snapshot(Mode mode, String detail, int sections, double milliseconds) {}
    private static volatile Snapshot current = new Snapshot(Mode.WAITING, "等待世界", 0, 0);
    private RenderStatus() {}
    public static Snapshot current() { return current; }
    public static void waiting(String detail) { current = new Snapshot(Mode.WAITING, detail, 0, 0); }
    public static void disabled() { current = new Snapshot(Mode.DISABLED, "已禁用", 0, 0); }
    public static void failed() { current = new Snapshot(Mode.FALLBACK, "故障回退，详见日志", 0, 0); }
    public static void active(int sections, double milliseconds) {
        current = new Snapshot(Mode.ACTIVE, "不透明地形接管中", sections, milliseconds);
    }
}
