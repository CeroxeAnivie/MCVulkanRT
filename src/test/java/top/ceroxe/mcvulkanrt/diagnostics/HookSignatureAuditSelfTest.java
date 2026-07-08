package top.ceroxe.mcvulkanrt.diagnostics;

public final class HookSignatureAuditSelfTest {
    private HookSignatureAuditSelfTest() {
    }

    public static void main(String[] args) {
        HookSignatureReport report = HookSignatureAudit.capture();
        if (!report.allPresent()) {
            throw new AssertionError("hook signature audit failed: " + report.summary());
        }
        System.out.println("HookSignatureAuditSelfTest passed: " + report.summary());
    }
}
