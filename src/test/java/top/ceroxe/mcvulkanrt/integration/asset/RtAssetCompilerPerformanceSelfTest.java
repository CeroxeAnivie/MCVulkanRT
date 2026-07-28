package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** Isolated-JVM performance evidence, free from preceding fault/oracle allocation history. */
public final class RtAssetCompilerPerformanceSelfTest {
    private RtAssetCompilerPerformanceSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        RtAssetCompilerSelfTest.PerformanceSample sample = RtAssetCompilerSelfTest.performanceGate();
        System.out.printf(
                "G7_HOST_PERFORMANCE_PASS builds=%d buildsPerSecond=%d p95Nanos=%d maxNanos=%d "
                        + "secondMaxNanos=%d maximumReservedBytes=%d%n",
                sample.builds(), sample.buildsPerSecond(), sample.p95Nanos(),
                sample.maximumNanos(), sample.secondMaximumNanos(), sample.maximumReservedBytes()
        );
    }
}
