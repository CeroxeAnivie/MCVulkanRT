package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.server.Bootstrap;

/**
 * First process boundary for the standalone vanilla oracle.
 *
 * <p>This intentionally does not construct {@code Minecraft}: the 26.2
 * constructor unconditionally creates a GLFW window and GPU surface. It only
 * establishes the same registry/bootstrap facts that model baking and direct
 * {@code SectionCompiler} invocation require in later host stages.</p>
 */
public final class HeadlessVanillaOracleBootstrap {
    private HeadlessVanillaOracleBootstrap() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        System.out.println("headless vanilla oracle bootstrap passed: version="
                + SharedConstants.getCurrentVersion().name());
    }
}
