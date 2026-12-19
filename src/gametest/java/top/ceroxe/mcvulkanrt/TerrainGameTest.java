package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import java.util.Set;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

public final class TerrainGameTest implements FabricClientGameTest {
    public static void updateCameraShake(net.minecraft.client.Minecraft client){AcceptanceBenchmark.updateCameraShake(client);AcceptanceBenchmark.updateHeightMotion(client);}

    private static void verifyRenderSettings(ClientGameTestContext context) {
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt rt off"));
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 100);
        long disabledFrames = TerrainRenderer.deliveredFrames();
        context.waitTicks(5);
        if (TerrainRenderer.deliveredFrames() != disabledFrames)
            throw new AssertionError("RT delivered a lighting frame while disabled");

        context.runOnClient(client -> {
            var connection = client.getConnection();
            connection.sendCommand("mcvulkanrt shadowScale 2");
            connection.sendCommand("mvrt bloom 75");
            connection.sendCommand("mvrt windSpeed 0");
            connection.sendCommand("mvrt photoExposure 1");
            connection.sendCommand("mvrt adaptation 130");
            connection.sendCommand("mvrt photoRecording 1");
            connection.sendCommand("mcvulkanrt directionalSpecular off");
            connection.sendCommand("mcvulkanrt shadowReconstruction off");
            connection.sendCommand("mcvulkanrt rt on");
        });
        context.waitFor(client -> TerrainRenderer.deliveredFrames() > disabledFrames
                && TerrainRenderer.shadowWidth() == (client.getWindow().getWidth() + 1) / 2, 600);
        if (RenderSettings.DIRECTIONAL_SPECULAR.enabled() || RenderSettings.SHADOW_RECONSTRUCTION.enabled())
            throw new AssertionError("The client command did not apply the lighting settings");
        if (RenderSettings.BLOOM.value() != 75 || RenderSettings.WIND_SPEED.value() != 0
                || RenderSettings.ADAPTATION.value() != 130 || RenderSettings.PHOTO_RECORDING.value() != 1)
            throw new AssertionError("New graphics parameters were not published during play");

        long unfilteredFrames = TerrainRenderer.deliveredFrames();
        context.runOnClient(client -> {
            var connection = client.getConnection();
            connection.sendCommand("mcvulkanrt directionalSpecular reset");
            connection.sendCommand("mcvulkanrt shadowReconstruction reset");
            connection.sendCommand("mcvulkanrt shadowMotion off");
            connection.sendCommand("mcvulkanrt shadowScale reset");
            for (String key : new String[]{"bloom", "windSpeed", "photoExposure", "adaptation", "photoRecording"})
                connection.sendCommand("mvrt " + key + " reset");
            connection.sendCommand("mcvulkanrt rt reset");
        });
        context.waitFor(client -> TerrainRenderer.deliveredFrames() > unfilteredFrames
                && TerrainRenderer.shadowWidth() == (client.getWindow().getWidth() + 2) / 3, 600);
        if (!RenderSettings.DIRECTIONAL_SPECULAR.enabled() || !RenderSettings.SHADOW_RECONSTRUCTION.enabled()
                || RenderSettings.SHADOW_MOTION.enabled())
            throw new AssertionError("The client command did not restore the expected lighting settings");
        context.runOnClient(client -> client.getConnection().sendCommand("mcvulkanrt shadowMotion reset"));
        MCVulkanRTClient.LOG.info("RENDER_SETTINGS_SMOKE_PASS: deliveredFrames={}", TerrainRenderer.deliveredFrames());
    }

    @Override public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("mcvulkanrt.visibleTextureAnimationsSmoke")) { VisibleTextureAnimationsGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.emissionSourceStressTest")) { EmissionSourceStressGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.renderOptionsScreenSmoke")) { RenderOptionsScreenGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.terrainFogOcclusionSmoke") || Boolean.getBoolean("mcvulkanrt.blockFaceCullingSmoke")) {
            TerrainDrawCullingGameTest.run(context);
            return;
        }
        if (Boolean.getBoolean("mcvulkanrt.entityTranslucentSortingSmoke")) { EntityTranslucentSortingGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.terrainTranslucentSortingSmoke")) { TerrainTranslucentSortingGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.entityOcclusionSmoke")) { EntityOcclusionGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.chunkBuildSmoke")) { ChunkBuildGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.torchCornerTest")) { TorchCornerGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.lampFaceTest")) { LampFaceGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.waterfallFacesTest")) { WaterfallFacesGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.contentBlocksTest")) { ContentBlocksGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.atmosphericFogTest")) { AtmosphericFogGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.cinematicAtmosphereTest")) { CinematicAtmosphereGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.oreVeinTest")) { OreVeinGameTest.run(context); return; }
        String startupRoute = System.getProperty("mcvulkanrt.startupRoute");
        if (startupRoute != null) { StartupWarmupGameTest.run(context, startupRoute); return; }
        String waterRoute = System.getProperty("mcvulkanrt.waterSweepRoute");
        if (waterRoute != null) { WaterSweepGameTest.run(context, waterRoute); return; }
        var glassSave = System.getProperty("mcvulkanrt.glassSweepSave");
        if (glassSave != null) { GlassSweepGameTest.run(context, glassSave); return; }
        String startupSave = System.getProperty("mcvulkanrt.startupProbeSave");
        if (startupSave != null) { AcceptanceBenchmark.probeSavedWorldStartup(context, startupSave); return; }
        if (Boolean.getBoolean("mcvulkanrt.opticalCausticTest") || Boolean.getBoolean("mcvulkanrt.localCausticTest")) {
            OpticalCausticGameTest.run(context, Boolean.getBoolean("mcvulkanrt.localCausticTest"));
            return;
        }
        String probeScene = System.getProperty("mcvulkanrt.dielectricProbeScene");
        if (probeScene != null) { top.ceroxe.mcvulkanrt.bridge.DielectricProbeGameTest.run(context, probeScene); return; }
        if (Boolean.getBoolean("mcvulkanrt.stainedGlassTorchTest")) { StainedGlassTorchGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.opticalResourcePackTest")) { OpticalResourcePackGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.vanillaWaterSmoke")) { LiquidSmokeChecks.run(context); return; }
        if(Boolean.getBoolean("mcvulkanrt.dielectricPerformance")){DielectricPerformanceChecks.run(context);return;}
        if(Boolean.getBoolean("mcvulkanrt.combinedStress")){CombinedStressBenchmark.run(context);return;}
        if(Boolean.getBoolean("mcvulkanrt.manualGeometryCheck")){top.ceroxe.mcvulkanrt.benchmark.ManualGeometryChecks.run(context);return;}
        if(Boolean.getBoolean("mcvulkanrt.atlasAnimationBridgeTest")){AtlasAnimationBridgeChecks.run(context);return;}
        if(Boolean.getBoolean("mcvulkanrt.lightBrightnessTest")){LightBrightnessChecks.run(context);return;}
        if(Boolean.getBoolean("mcvulkanrt.acceptanceSuite")){AcceptanceBenchmark.run(context);return;}
        if (Boolean.getBoolean("mcvulkanrt.buildLightGallery")) { LightGalleryGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.coloredLightTest")) { ColoredLightGameTest.run(context); return; }
        if (Boolean.getBoolean("mcvulkanrt.localLightTest")) {
            LocalLightGameTest.run(context);
            return;
        }
        if (Boolean.getBoolean("mcvulkanrt.nativeResizeControl")) {
            nativeResizeControl(context);
            return;
        }
        if (Boolean.getBoolean("mcvulkanrt.benchmark")) {
            ComplexTerrainBenchmark.run(context);
            return;
        }
        context.runOnClient(client -> {
            client.options.framerateLimit().set(260);
            client.options.enableVsync().set(false);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            if (Boolean.getBoolean("mcvulkanrt.hazeCheck")) client.options.renderDistance().set(12);
            // Vignette adapts over time and would change the sky between otherwise identical screenshots.
            client.options.vignette().set(false);
            // Falling leaf particles move between A/B screenshots and are outside the terrain shadow contract.
            client.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL);
            client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
            client.options.maxAnisotropyBit().set(3);
            client.options.textureFiltering().set(net.minecraft.client.TextureFilteringMethod.ANISOTROPIC);
        });
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var preset = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                    .getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(preset));
            creator.setSeed("20261025");
        }).create()) {
            String previousDisabled = System.getProperty("mcvulkanrt.disabled");
            try {
                System.clearProperty("mcvulkanrt.disabled");
                world.getServer().runOnServer(server -> {
                    var commands = server.getCommands();
                    var source = server.createCommandSourceStack();
                    commands.performPrefixedCommand(source, "time set noon");
                    commands.performPrefixedCommand(source, "gamerule minecraft:advance_time false");
                    commands.performPrefixedCommand(source, "gamerule minecraft:advance_weather false");
                    commands.performPrefixedCommand(source, "weather clear");
                    commands.performPrefixedCommand(source, "gamemode spectator @a");
                    var player = server.getPlayerList().getPlayers().getFirst();
                    var level = server.overworld();
                    int x = player.blockPosition().getX(), z = player.blockPosition().getZ();
                    int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    for (int dx = -1; dx <= 0; dx++) for (int dy = 0; dy < 5; dy++)
                        for (int dz = 9; dz <= 10; dz++) level.setBlockAndUpdate(new BlockPos(x + dx, ground + dy, z + dz), Blocks.STONE.defaultBlockState());
                    var leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
                    for (int dx = 3; dx <= 4; dx++) for (int dy = 4; dy <= 6; dy++)
                        for (int dz = 10; dz <= 11; dz++) level.setBlockAndUpdate(new BlockPos(x + dx, ground + dy, z + dz), leaves);
                    player.teleportTo(level, x - 4.5, ground + 9, z + 1.5, Set.of(), 0, 25, true);
                });
                if (Boolean.getBoolean("mcvulkanrt.hazeCheck")) {
                    // Fixed contrast targets behind the near stone column, in the daylight haze range.
                    world.getServer().runOnServer(server -> {
                        var player = server.getPlayerList().getPlayers().getFirst();
                        var level = server.overworld();
                        var origin = player.blockPosition().offset(0, -9, 0);
                        server.getPlayerList().setViewDistance(12);
                        for (int d : new int[]{45,90,135}) for (int x = -40; x < 40; x++) for (int h = 0; h < 16; h++) {
                            var block = (x & 8) == 0 ? Blocks.COAL_BLOCK : Blocks.SMOOTH_QUARTZ;
                            level.setBlockAndUpdate(origin.offset(x, h + (d - 45) / 3, d), block.defaultBlockState());
                        }
                    });
                    context.waitFor(mc -> mc.level.getBlockState(mc.player.blockPosition().offset(0, 23, 135)).is(Blocks.COAL_BLOCK), 600);
                } else world.getConnection().waitForChunksRender();
                context.runOnClient(client -> {
                    client.player.setXRot(25);
                    client.player.setYRot(0);
                });
                long initialFrames = TerrainRenderer.deliveredFrames();
                boolean renderSettingsSmoke = Boolean.getBoolean("mcvulkanrt.renderSettingsSmoke");
                context.waitFor(client -> {
                    if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK)
                        throw new AssertionError("RT initialization failed: " + RenderStatus.current());
                    return TerrainRenderer.deliveredFrames() >= initialFrames + 5;
                }, renderSettingsSmoke ? 7_200 : 600); // A cold driver cache can spend over two minutes creating PSOs.
                if (Boolean.getBoolean("mcvulkanrt.hazeCheck")) {
                    world.getServer().runCommand("time set noon");
                    context.runOnClient(mc -> mc.player.setXRot(-5));
                    context.waitTicks(50);
                    context.takeScreenshot("haze-noon");
                    world.getServer().runCommand("time set midnight");
                    context.waitTicks(50);
                    context.takeScreenshot("haze-midnight");
                    if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) throw new AssertionError(RenderStatus.current());
                    MCVulkanRTClient.LOG.info("HAZE_CHECK_PASS: noon midnight");
                    return;
                }
                if (renderSettingsSmoke) {
                    verifyRenderSettings(context);
                    RenderOptionsScreenGameTest.verifyPreview(context);
                    if (Boolean.getBoolean("mcvulkanrt.zoomSmoke")) {
                        world.getServer().runCommand("gamemode creative @a");
                        context.waitFor(mc -> mc.player.isCreative(), 100);
                        ZoomCheck.run(context);
                    }
                    if (Boolean.getBoolean("mcvulkanrt.measureGraphics")) GraphicsImpactCheck.run(context);
                    return;
                }
                long initialTraces = TerrainRenderer.tracedFrames();
                for (int i = 0; i < 6; i++) {
                    final int yaw = -4 + i * 2;
                    context.runOnClient(client -> client.player.setYRot(yaw));
                    context.waitTicks(10);
                }
                context.runOnClient(client -> {
                    if (RenderStatus.current().mode() != RenderStatus.Mode.ACTIVE) {
                        throw new AssertionError("Terrain delivery stopped while moving the camera: " + RenderStatus.current());
                    }
                    if (TerrainRenderer.tracedFrames() <= initialTraces) throw new AssertionError("Camera changes must deliver fresh lighting");
                });
                long stationaryStart = TerrainRenderer.tracedFrames();
                context.waitFor(client -> TerrainRenderer.tracedFrames() > stationaryStart + 5, 100);
                context.takeScreenshot("mcvulkanrt-noon-terrain");
                world.getServer().runOnServer(server -> server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack(), "time set 9000"));
                context.waitFor(client -> TerrainBridge.environment().sunDirectionX() > .25f, 100);
                context.waitTicks(60);
                var screenshot = context.takeScreenshot("mcvulkanrt-terrain-shadow");
                context.runOnClient(client -> MCVulkanRTClient.LOG.info(
                        "MCVULKANRT_TERRAIN_GAME_TEST_OK: delivered={}, FPS={}, status={}, environment={}, screenshot={}",
                        TerrainRenderer.deliveredFrames(), client.getFps(), RenderStatus.current(), TerrainBridge.environment(), screenshot));
                System.setProperty("mcvulkanrt.disabled", "true");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 60);
                var nativeReference = context.takeScreenshot("mcvulkanrt-native-reference");
                ShadowVisualChecks.compare(nativeReference, screenshot, true);
                long beforeResume = TerrainRenderer.deliveredFrames();
                System.clearProperty("mcvulkanrt.disabled");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                        && TerrainRenderer.deliveredFrames() > beforeResume, 100);
                MCVulkanRTClient.LOG.info("MCVULKANRT_TOGGLE_RESUME_OK");
                world.getServer().runCommand("time set midnight");
                context.waitFor(client -> TerrainBridge.environment().sunIntensity() == 0, 100);
                context.waitTicks(60);
                var nightRt = context.takeScreenshot("mcvulkanrt-night-rt");
                System.setProperty("mcvulkanrt.disabled", "true");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 60);
                var nightNative = context.takeScreenshot("mcvulkanrt-night-native");
                ShadowVisualChecks.compare(nightNative, nightRt, top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.moonIntensity()>0);
                world.getServer().runCommand("time set 9000");
                System.clearProperty("mcvulkanrt.disabled");
                waitForDelivery(context, 960, 540);
                if (Boolean.getBoolean("mcvulkanrt.lifecycleStress")) resize(context);
                if (Boolean.getBoolean("mcvulkanrt.resourceReload")) reloadResources(context);
            } finally {
                if (previousDisabled == null) System.clearProperty("mcvulkanrt.disabled");
                else System.setProperty("mcvulkanrt.disabled", previousDisabled);
                // Stop before disconnecting, including on assertion/screenshot failure:
                // avoids the Fabric scheduler's barrier during IntegratedServer.halt.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }

    private static void waitForDelivery(ClientGameTestContext context, int width, int height) {
        long before = TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) {
                throw new AssertionError("RT lifecycle failed: " + RenderStatus.current());
            }
            var target = client.gameRenderer.mainRenderTarget();
            return target.width == width && target.height == height
                    && RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE
                    && TerrainRenderer.deliveredFrames() >= before + 5;
        }, 600);
    }

    private static void resize(ClientGameTestContext context) {
        for (int[] size : new int[][]{{1920, 1080}, {2560, 1600}, {960, 540}}) {
            context.runOnClient(client -> client.getWindow().setWindowed(size[0], size[1]));
            // Let Minecraft recreate the Vulkan swapchain before polling the new target.
            context.waitTicks(30);
            waitForDelivery(context, size[0], size[1]);
            var rt = context.takeScreenshot("mcvulkanrt-resize-" + size[0] + "x" + size[1]);
            if (size[0] == 2560) {
                System.setProperty("mcvulkanrt.disabled", "true");
                context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 120);
                var nativeImage = context.takeScreenshot("mcvulkanrt-resize-2560x1600-native");
                ShadowVisualChecks.compare(nativeImage, rt, true);
                System.clearProperty("mcvulkanrt.disabled");
                waitForDelivery(context, size[0], size[1]);
            }
            MCVulkanRTClient.LOG.info("RT_RESIZE_OK: extent={}x{}, delivered={}", size[0], size[1], TerrainRenderer.deliveredFrames());
        }
    }

    private static void reloadResources(ClientGameTestContext context) {
        var reload = context.computeOnClient(client -> client.reloadResourcePacks());
        context.waitFor(client -> reload.isDone(), 1200);
        reload.join();
        context.waitTicks(60);
        waitForDelivery(context, 960, 540);
        var afterReload = context.takeScreenshot("mcvulkanrt-resource-reload-rt");
        System.setProperty("mcvulkanrt.disabled", "true");
        context.waitFor(client -> RenderStatus.current().mode() == RenderStatus.Mode.DISABLED, 120);
        var nativeReference = context.takeScreenshot("mcvulkanrt-resource-reload-native");
        ShadowVisualChecks.compare(nativeReference, afterReload, true);
        System.clearProperty("mcvulkanrt.disabled");
        waitForDelivery(context, 960, 540);
        MCVulkanRTClient.LOG.info("RT_RESOURCE_RELOAD_OK: delivered={}", TerrainRenderer.deliveredFrames());
    }

    private static void nativeResizeControl(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.enableVsync().set(false);
            client.options.framerateLimit().set(260);
        });
        try (var world = context.worldBuilder().create()) {
            try {
                world.getConnection().waitForChunksRender();
                for (int[] size : new int[][]{{1920, 1080}, {960, 540}}) {
                    context.runOnClient(client -> client.getWindow().setWindowed(size[0], size[1]));
                    context.waitFor(client -> client.gameRenderer.mainRenderTarget().width == size[0]
                            && client.gameRenderer.mainRenderTarget().height == size[1], 200);
                    context.waitTicks(30);
                    if (TerrainRenderer.deliveredFrames() != 0) throw new AssertionError("RT opened during native control");
                    MCVulkanRTClient.LOG.info("NATIVE_RESIZE_CONTROL_OK: {}x{}, RT never opened", size[0], size[1]);
                }
            } finally {
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }
}
