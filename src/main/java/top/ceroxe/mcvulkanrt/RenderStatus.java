package top.ceroxe.mcvulkanrt;

public final class RenderStatus {
    public enum Mode { WAITING, ACTIVE, DISABLED, FALLBACK }
    public record Snapshot(Mode mode, String detail, int sections, double milliseconds) {}
    private static volatile Snapshot current = new Snapshot(Mode.WAITING, "等待世界", 0, 0);
    private static volatile String demonstration;
    private RenderStatus() {}
    public static Snapshot current() { return current; }
    public static String demonstration() { return demonstration; }
    public static void demonstration(String message) { demonstration = message; }
    public static void waiting(String detail) { current = new Snapshot(Mode.WAITING, detail, 0, 0); }
    public static void disabled() { current = new Snapshot(Mode.DISABLED, "已禁用", 0, 0); }
    public static void failed() { current = new Snapshot(Mode.FALLBACK, "故障回退，详见日志", 0, 0); }
    public static void active(int sections, double milliseconds) {
        current = new Snapshot(Mode.ACTIVE, "硬件光追直接光 + 一跳漫反射 · 原版画面", sections, milliseconds);
    }
}
