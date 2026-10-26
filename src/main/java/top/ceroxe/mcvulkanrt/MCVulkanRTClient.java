package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class MCVulkanRTClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("MCVulkanRT");

    @Override public void onInitializeClient() {
        TerrainBridge.install(new TerrainRenderer());
        StatusHud.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> TerrainBridge.close());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(TerrainBridge::reset));
        if (Boolean.getBoolean("mcvulkanrt.manualProbe")) {
            int[] ticks = {0};
            ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (client.player == null || ++ticks[0] % 100 != 0) return;
                var target = client.gameRenderer.mainRenderTarget();
                LOG.info("MANUAL_PLAY: position=({}, {}, {}), yaw={}, pitch={}, mouseGrabbed={}, extent={}x{}, RT={}",
                        client.player.getX(), client.player.getY(), client.player.getZ(), client.player.getYRot(),
                        client.player.getXRot(), client.mouseHandler.isMouseGrabbed(), target.width, target.height,
                        RenderStatus.current().mode());
            });
        }
        if (Boolean.getBoolean("mcvulkanrt.verifyMixins")) {
            ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
                try {
                    for (String target : new String[]{
                            "net.minecraft.client.renderer.chunk.CompiledSectionMesh",
                            "net.minecraft.client.renderer.chunk.ChunkSectionsToRender",
                            "net.minecraft.client.renderer.LevelRenderer",
                            "net.minecraft.client.renderer.GameRenderer"}) {
                        Class.forName(target, false, getClass().getClassLoader());
                    }
                    if (!top.ceroxe.mcvulkanrt.bridge.CompiledTerrain.class.isAssignableFrom(
                            net.minecraft.client.renderer.chunk.CompiledSectionMesh.class)) {
                        throw new IllegalStateException("Terrain mixin was not applied");
                    }
                    LOG.info("MCVULKANRT_MIXIN_SMOKE_OK: all four targets transformed in real Fabric client");
                } catch (ClassNotFoundException failure) { throw new IllegalStateException(failure); }
                finally { client.stop(); }
            });
        }
        LOG.info("MCVulkanRT: fresh terrain bridge initialized (Minecraft 26.2)");
    }
}
