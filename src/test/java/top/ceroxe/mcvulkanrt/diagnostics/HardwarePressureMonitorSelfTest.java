package top.ceroxe.mcvulkanrt.diagnostics;

public final class HardwarePressureMonitorSelfTest {
    private HardwarePressureMonitorSelfTest() {
    }

    public static void main(String[] args) {
        parsesNvidiaSmiCsv();
        rejectsUnexpectedNvidiaSmiCsv();
        formatsUnavailableSnapshot();
        System.out.println("HardwarePressureMonitorSelfTest passed");
    }

    private static void parsesNvidiaSmiCsv() {
        HardwarePressureMonitor.GpuSample sample = HardwarePressureMonitor.parseNvidiaSmiCsv(
                "NVIDIA GeForce RTX 5080 Laptop GPU, 97, 8123, 16303, 71"
        );
        require(sample.available(), "sample should be available");
        require("NVIDIA GeForce RTX 5080 Laptop GPU".equals(sample.name()), "gpu name mismatch");
        require(sample.utilizationPercent() == 97, "gpu utilization mismatch");
        require(sample.memoryUsedMiB() == 8123, "vram used mismatch");
        require(sample.memoryTotalMiB() == 16303, "vram total mismatch");
        require(sample.temperatureCelsius() == 71, "temperature mismatch");
    }

    private static void rejectsUnexpectedNvidiaSmiCsv() {
        HardwarePressureMonitor.GpuSample sample = HardwarePressureMonitor.parseNvidiaSmiCsv("broken");
        require(!sample.available(), "broken output should be unavailable");
        require("nvidiaSmiUnexpectedOutput".equals(sample.reason()), "unexpected-output reason mismatch");
    }

    private static void formatsUnavailableSnapshot() {
        HardwarePressureMonitor.Snapshot snapshot = new HardwarePressureMonitor.Snapshot(
                false,
                0L,
                -1.0D,
                -1.0D,
                0L,
                0L,
                0L,
                0L,
                0L,
                "unavailable",
                -1,
                -1,
                -1,
                -1,
                "disabled"
        );
        String log = snapshot.asLogFragment();
        require(log.contains("hardwarePressure{"), "log fragment should include marker");
        require(log.contains("reason=disabled"), "log fragment should include disabled reason");
        require(snapshot.overlayFragment().contains("CPU unknown"), "overlay should tolerate unknown CPU");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
