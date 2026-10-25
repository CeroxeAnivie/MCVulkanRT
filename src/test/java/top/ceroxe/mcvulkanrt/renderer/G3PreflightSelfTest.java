package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;

/** Verifies the smoke-free, deterministic G3 preflight gate. */
public final class G3PreflightSelfTest {
    private G3PreflightSelfTest() {
    }

    public static void main(String[] args) {
        SemanticFramePackage complete = G3FullDrawPackageAdmissionSelfTest.packageValue(true);
        G3Preflight.Report clear = G3Preflight.inspect(List.of(complete));
        require(clear.clear(), "complete package unexpectedly blocked: " + clear.format());

        SemanticFramePackage rejected = SemanticFramePackage.rejected(20L, "uniform descriptor is missing");
        G3Preflight.Report blocked = G3Preflight.inspect(List.of(rejected, rejected));
        require(!blocked.clear(), "rejected package crossed the preflight gate");
        require(blocked.packageCount() == 2 && blocked.blockers().size() == 1,
                "preflight did not deduplicate stable blockers: " + blocked.format());
        G3Preflight.Finding finding = blocked.blockers().get(0);
        require(finding.reasonCode().equals("UNIFORM_OWNERSHIP_UNPROVEN"),
                "preflight classification drifted: " + finding);
        require(blocked.format().equals(blocked.format()), "preflight format is not deterministic");
        System.out.println("G3_PREFLIGHT_OK clear=true deduplicated=true stable=true");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
