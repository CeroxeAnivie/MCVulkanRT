package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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
    @Override
    public void onInitializeClient() {
        RenderSettings.load(FirstInstall.settingsFile());
        RenderSettingsCommand.register();
        var cameraKeys = net.minecraft.client.KeyMapping.Category.register(
                net.minecraft.resources.Identifier.fromNamespaceAndPath("mcvulkanrt", "camera"));
        ViewZoom.register(cameraKeys);
        top.ceroxe.mcvulkanrt.ui.UiTheme.register();
        OpticalProfileReload.register();
        TerrainBridge.install(new TerrainRenderer());
        StatusHud.register(cameraKeys);
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            TerrainBridge.clientStarted();
            LOG.info("Client started: renderDistance={}, liquidMediaEnabled={}",
                    client.options.renderDistance().get(), LiquidMedia.enabled());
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
