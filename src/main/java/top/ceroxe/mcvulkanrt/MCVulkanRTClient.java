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
    private static boolean releasePointer;

    @Override public void onInitializeClient() {
        top.ceroxe.mcvulkanrt.bridge.GraphicsPreference.initialize();
        top.ceroxe.mcvulkanrt.diagnostics.CostRecording.start();
        top.ceroxe.mcvulkanrt.diagnostics.DiagnosticKeys.register();
        TerrainBridge.install(new TerrainRenderer());
        StatusHud.register();
        top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.register();
        top.ceroxe.mcvulkanrt.medium.MediumWorld.register();
        LOG.info("MCVULKANRT_MEDIUM_MODE: enabled={}, labelled-medium sources retained; native color + compact RT direct lighting",
                top.ceroxe.mcvulkanrt.medium.MediumWorld.enabled());
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            if (!Boolean.getBoolean("mcvulkanrt.verifyMixins") && !Boolean.getBoolean("mcvulkanrt.nativeResizeControl"))
                TerrainBridge.prepare();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            try {TerrainBridge.close();}
            finally {
                try {top.ceroxe.mcvulkanrt.diagnostics.GlCosts.close();}
                finally {
                    try {top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.finish();}
                    finally {
                        top.ceroxe.mcvulkanrt.renderer.FrameDelivery.shutdownCompletions();
                        top.ceroxe.mcvulkanrt.diagnostics.CostRecording.close();
                    }
                }
            }
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> {
            TerrainBridge.prepare();
            // Leave the cursor usable on entry. Minecraft keeps native ownership: clicking the
            // game window grabs it again, and any screen still releases it as usual.
            releasePointer = true;
        }));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.synchronizeWorld(client.level);
            if (!releasePointer || client.level == null || client.gui.screen() != null) return;
            if (client.mouseHandler.isMouseGrabbed()) client.mouseHandler.releaseMouse();
            releasePointer = false;
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            releasePointer = false;
            TerrainBridge.reset(); top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.reset();
        }));
        if (Boolean.getBoolean("mcvulkanrt.manualProbe")) {
            int[] ticks = {0};
            ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (client.player == null || ++ticks[0] % 100 != 0) return;
                var target = client.gameRenderer.mainRenderTarget();
                var terrain = TerrainBridge.snapshot();
                long sourceBytes = terrain == null ? 0 : terrain.sections().stream()
                        .mapToLong(section -> section.mesh().ownedArrayBytes()).sum();
                LOG.info("MANUAL_PLAY: position=({}, {}, {}), yaw={}, pitch={}, mouseGrabbed={}, screen={}, paused={}, extent={}x{}, RT={}, sourceArraysMiB={}, heapUsedMiB={}, timings={}, lights={}, pendingLightChunks={}, particleLights={}, layerLights={}, rejectedLights={}, media={}",
                        client.player.getX(), client.player.getY(), client.player.getZ(), client.player.getYRot(),
                        client.player.getXRot(), client.mouseHandler.isMouseGrabbed(),
                        client.gui.screen() == null ? "game" : client.gui.screen().getClass().getSimpleName(), client.isPaused(),
                        target.width, target.height, RenderStatus.current().mode(), sourceBytes / 1048576,
                        (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576,
                        FrameTimings.current(), top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.index().sourceCount(),
                        top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks(),
                        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.particleSources(),
                        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.layerSources(),
                        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.rejectedSources(),
                        top.ceroxe.mcvulkanrt.medium.MediumWorld.statistics());
            });
        }
        if (Boolean.getBoolean("mcvulkanrt.verifyMixins")) {
            ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
                try {
                    for (String target : new String[]{
                            "net.minecraft.client.renderer.chunk.CompiledSectionMesh",
                            "net.minecraft.client.renderer.chunk.ChunkSectionsToRender",
                            "net.minecraft.client.renderer.LevelRenderer",
                            "net.minecraft.client.renderer.GameRenderer",
                            "net.minecraft.client.renderer.extract.LevelExtractor",
                            "net.minecraft.client.renderer.entity.EntityRenderer",
                            "net.minecraft.world.entity.LivingEntity",
                            "net.minecraft.client.renderer.StagedVertexBuffer$Draw",
                            "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group",
                            "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedFrame"}) {
                        Class.forName(target, false, getClass().getClassLoader());
                    }
                    if (!top.ceroxe.mcvulkanrt.bridge.CompiledTerrain.class.isAssignableFrom(
                            net.minecraft.client.renderer.chunk.CompiledSectionMesh.class)) {
                        throw new IllegalStateException("Terrain mixin was not applied");
                    }
                    LOG.info("MCVULKANRT_MIXIN_SMOKE_OK: all capture targets transformed in real Fabric client");
                } catch (ClassNotFoundException failure) { throw new IllegalStateException(failure); }
                finally { client.stop(); }
            });
        }
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> LOG.info("MCVULKANRT_DISPLAY: {}",
                com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo()));
        LOG.info("MCVulkanRT: RTXPT {} classic direct-only lighting, GI/RR disabled; native Minecraft color, transparent layers, hands and HUD (26.2)", RenderStatus.RENDERER_VERSION);
    }
}
