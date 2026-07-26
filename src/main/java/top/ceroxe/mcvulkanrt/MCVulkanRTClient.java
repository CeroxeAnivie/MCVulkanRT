package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import top.ceroxe.mcvulkanrt.bridge.MinecraftRtBridge;

/**
 * Fabric owns discovery only; all renderer state remains inside the explicitly
 * closable bridge so Minecraft shutdown has one deterministic owner.
 */
public final class MCVulkanRTClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        MinecraftRtBridge.initialize();
    }
}
