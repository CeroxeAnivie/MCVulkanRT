package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import top.ceroxe.mcvulkanrt.bridge.OpticalProfileReload;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.diagnostics.ClientDiagnostics;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class MCVulkanRTClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("MCVulkanRT");
    public static final int DEFAULT_RENDER_DISTANCE = 12;

    @Override
    public void onInitializeClient() {
        RenderSettings.load(FabricLoader.getInstance().getConfigDir().resolve("mcvulkanrt-render.properties"));
        RenderSettingsCommand.register();
        OpticalProfileReload.register();
        TerrainBridge.install(new TerrainRenderer());
        StatusHud.register();
        // Requested startup default; the player can still change it in video settings.
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            TerrainBridge.clientStarted();
            client.options.renderDistance().set(DEFAULT_RENDER_DISTANCE);
            LOG.info("Applied client defaults: renderDistance={}, liquidMediaEnabled={}",
                    DEFAULT_RENDER_DISTANCE, LiquidMedia.enabled());
        });
        ClientBlockLights.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> TerrainBridge.shutdown());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            TerrainBridge.reset();
            ClientDynamicLights.reset();
            TerrainBridge.startupWarmup();
        }));
        ClientDiagnostics.register();
        LOG.info("MCVulkanRT: native Minecraft controls with colored hardware-RT terrain direct light (Minecraft 26.2)");
    }
}
