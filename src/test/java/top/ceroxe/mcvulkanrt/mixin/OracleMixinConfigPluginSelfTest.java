package top.ceroxe.mcvulkanrt.mixin;

/** Verifies that disabled observation adds no per-block mixin to target bytecode. */
public final class OracleMixinConfigPluginSelfTest {
    private static final String TRACE_PROPERTY = "mcvulkanrt.oracleTrace.enabled";
    private static final String REPLAY_PROPERTY = "mcvulkanrt.oracleReplay.enabled";

    private OracleMixinConfigPluginSelfTest() {
    }

    public static void main(String[] args) {
        String previousTrace = System.getProperty(TRACE_PROPERTY);
        String previousReplay = System.getProperty(REPLAY_PROPERTY);
        try {
            OracleMixinConfigPlugin plugin = new OracleMixinConfigPlugin();
            System.clearProperty(TRACE_PROPERTY);
            System.clearProperty(REPLAY_PROPERTY);
            require(!plugin.shouldApplyMixin("target", "top.ceroxe.mcvulkanrt.mixin.SectionCompilerOracleMixin"),
                    "disabled trace must omit the per-block SectionCompiler observer");
            require(!plugin.shouldApplyMixin("target", "top.ceroxe.mcvulkanrt.mixin.accessor.FluidRendererAccessor"),
                    "disabled trace must omit its fluid accessor");
            require(plugin.shouldApplyMixin("target", "top.ceroxe.mcvulkanrt.mixin.LevelRendererMixin"),
                    "Oracle gating must not suppress unrelated renderer mixins");

            System.setProperty(TRACE_PROPERTY, "true");
            require(plugin.shouldApplyMixin("target", "top.ceroxe.mcvulkanrt.mixin.SectionCompilerOracleMixin"),
                    "explicit trace observation must enable the SectionCompiler observer");
            System.clearProperty(TRACE_PROPERTY);
            System.setProperty(REPLAY_PROPERTY, "true");
            require(plugin.shouldApplyMixin("target", "top.ceroxe.mcvulkanrt.mixin.SectionCompilerOracleMixin"),
                    "runtime replay must enable the trace source it consumes");
        } finally {
            restore(TRACE_PROPERTY, previousTrace);
            restore(REPLAY_PROPERTY, previousReplay);
        }
    }

    private static void restore(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
