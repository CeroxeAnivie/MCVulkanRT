package top.ceroxe.mcvulkanrt.diagnostics;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import top.ceroxe.mcvulkanrt.FrameTimings;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;

public final class ClientDiagnostics {
    private static final int PLAY_SAMPLE_INTERVAL_TICKS = 100;
    private static final int BYTES_PER_MIB = 1024 * 1024;
    private static final String[] SMOKE_TARGETS = {
            "net.minecraft.client.renderer.chunk.CompiledSectionMesh",
            "net.minecraft.client.renderer.chunk.ChunkSectionsToRender",
            "net.minecraft.client.renderer.LevelRenderer",
            "net.minecraft.client.renderer.GameRenderer"
    };

    private ClientDiagnostics() {}

    public static void register() {
        if (Boolean.getBoolean("mcvulkanrt.manualProbe")) {
            ClientTickEvents.END_CLIENT_TICK.register(new ManualPlayProbe());
        }
        if (Boolean.getBoolean("mcvulkanrt.verifyMixins")) {
            ClientLifecycleEvents.CLIENT_STARTED.register(ClientDiagnostics::verifyMixins);
        }
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> MCVulkanRTClient.LOG.info("MCVULKANRT_DISPLAY: {}",
                RenderSystem.getDevice().getDeviceInfo()));
    }

    private static void verifyMixins(Minecraft client) {
        try {
            var loader = MCVulkanRTClient.class.getClassLoader();
            for (String target : SMOKE_TARGETS) {
                try {
                    Class.forName(target, false, loader);
                } catch (ClassNotFoundException failure) {
                    throw new IllegalStateException("Could not load mixin smoke target: " + target, failure);
                }
            }
            if (!CompiledTerrain.class.isAssignableFrom(CompiledSectionMesh.class)) {
                throw new IllegalStateException("Terrain mixin was not applied");
            }
            MCVulkanRTClient.LOG.info("MCVULKANRT_MIXIN_SMOKE_OK: all four targets transformed in real Fabric client");
        } finally {
            client.stop();
        }
    }

    private static final class ManualPlayProbe implements ClientTickEvents.EndTick {
        private int worldTicks;

        @Override
        public void onEndTick(Minecraft client) {
            var player = client.player;
            if (player == null || ++worldTicks % PLAY_SAMPLE_INTERVAL_TICKS != 0) return;
            var target = client.gameRenderer.mainRenderTarget();
            var terrain = TerrainBridge.snapshot();
            long sourceBytes = terrain == null ? 0 : terrain.sections().stream()
                    .mapToLong(section -> section.mesh().ownedArrayBytes()).sum();
            var runtime = Runtime.getRuntime();
            long heapUsedMiB = (runtime.totalMemory() - runtime.freeMemory()) / BYTES_PER_MIB;
            var screen = client.gui.screen();
            MCVulkanRTClient.LOG.info("MANUAL_PLAY: position=({}, {}, {}), yaw={}, pitch={}, mouseGrabbed={}, "
                            + "screen={}, paused={}, extent={}x{}, RT={}, sourceArraysMiB={}, heapUsedMiB={}, "
                            + "timings={}, lights={}, pendingLightChunks={}, particleLights={}, layerLights={}, rejectedLights={}",
                    player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                    client.mouseHandler.isMouseGrabbed(), screen == null ? "game" : screen.getClass().getSimpleName(),
                    client.isPaused(), target.width, target.height, RenderStatus.current().mode(),
                    sourceBytes / BYTES_PER_MIB, heapUsedMiB, FrameTimings.current(), ClientBlockLights.index().sourceCount(),
                    ClientBlockLights.pendingChunks(), ClientDynamicLights.particleSources(),
                    ClientDynamicLights.layerSources(), ClientDynamicLights.rejectedSources());
        }
    }
}
