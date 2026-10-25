package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class TerrainGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.framerateLimit().set(260);
            client.options.enableVsync().set(false);
        });
        try (var world = context.worldBuilder().create()) {
            String previousDisabled = System.getProperty("mcvulkanrt.disabled");
            try {
                System.clearProperty("mcvulkanrt.disabled");
                world.getServer().runOnServer(server -> {
                    var commands = server.getCommands();
                    var source = server.createCommandSourceStack();
                    commands.performPrefixedCommand(source, "time set noon");
                    commands.performPrefixedCommand(source, "fill -3 -60 6 -2 -57 7 stone");
                    commands.performPrefixedCommand(source, "fill 2 -60 8 3 -57 9 oak_leaves[persistent=true]");
                });
                world.getConnection().waitForChunksRender();
                context.runOnClient(client -> {
                    client.player.setXRot(25);
                    client.player.setYRot(-40);
                });
                long initialFrames = TerrainRenderer.deliveredFrames();
                context.waitFor(client -> TerrainRenderer.deliveredFrames() >= initialFrames + 5, 600);
                for (int i = 0; i < 6; i++) {
                    final int yaw = -40 + i * 10;
                    context.runOnClient(client -> client.player.setYRot(yaw));
                    context.waitTicks(10);
                }
                context.runOnClient(client -> {
                    if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) {
                        throw new AssertionError("Terrain delivery stopped while moving the camera: " + RenderStatus.current());
                    }
                });
                context.takeScreenshot("mcvulkanrt-noon-terrain");
                world.getServer().runOnServer(server -> server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack(), "time set 9000"));
                context.waitFor(client -> TerrainBridge.environment().sunDirectionX() > .25f, 100);
                var screenshot = context.takeScreenshot("mcvulkanrt-terrain-shadow");
                context.runOnClient(client -> MCVulkanRTClient.LOG.info(
                        "MCVULKANRT_TERRAIN_GAME_TEST_OK: delivered={}, FPS={}, status={}, environment={}, screenshot={}",
                        TerrainRenderer.deliveredFrames(), client.getFps(), RenderStatus.current(), TerrainBridge.environment(), screenshot));
                System.setProperty("mcvulkanrt.disabled", "true");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 60);
                context.takeScreenshot("mcvulkanrt-native-reference");
                long beforeResume = TerrainRenderer.deliveredFrames();
                System.clearProperty("mcvulkanrt.disabled");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > beforeResume, 100);
                MCVulkanRTClient.LOG.info("MCVULKANRT_TOGGLE_RESUME_OK");
            } finally {
                if (previousDisabled == null) System.clearProperty("mcvulkanrt.disabled");
                else System.setProperty("mcvulkanrt.disabled", previousDisabled);
                // Stop before disconnecting, including on assertion/screenshot failure:
                // avoids the Fabric scheduler's barrier during IntegratedServer.halt.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }
}
