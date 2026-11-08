package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.renderer.FrameTlasCertificateChecks;

/** Runs before any world opens, so the fixture owns all RT renderer work. */
public final class FrameTlasCertificateGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        run(context);
    }

    public static void run(ClientGameTestContext context) {
        context.runOnClient(client -> {
            if (client.level != null) throw new AssertionError("Certificate fixture must run before opening a world");
        });
        try {
            FrameTlasCertificateChecks.run();
        } catch (Exception failure) {
            throw new AssertionError("Frame TLAS certificate GPU fixture failed", failure);
        }
    }
}