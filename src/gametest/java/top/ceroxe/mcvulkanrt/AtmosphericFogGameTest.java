package top.ceroxe.mcvulkanrt;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.DielectricSweepProbe;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Pins geometry, noon light, and camera pose so changes in air visibility can be inspected independently. */
final class AtmosphericFogGameTest {
    static void run(ClientGameTestContext context) {
        try (var world = context.worldBuilder().adjustSettings(creator -> {
            var flat = creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));
            creator.setGenerateStructures(false);
            creator.setAllowCommands(true);
        }).create()) {
            try {
                context.runOnClient(client -> {
                    client.options.renderDistance().set(12);
                    client.options.setCameraType(CameraType.FIRST_PERSON);
                    client.options.pauseOnLostFocus = false;
                });
                for (var command : List.of("gamemode spectator @a", "tp @a 0 -47 0 0 0", "forceload add -16 0 16 112",
                        "gamerule minecraft:advance_time false", "time set noon", "weather clear")) world.getServer().runCommand(command);
                world.getConnection().waitForChunksRender(false, 2400);
                for (var command : List.of("fill -15 -60 3 15 -51 32 minecraft:sandstone", "fill -16 -51 2 -16 -47 33 minecraft:sandstone",
                        "fill 16 -51 2 16 -47 33 minecraft:sandstone", "fill -15 -51 2 15 -47 2 minecraft:sandstone",
                        "fill -15 -60 33 15 -43 36 minecraft:sandstone", "fill -15 -50 3 15 -47 32 minecraft:water",
                        "fill -3 -46 33 3 -38 33 minecraft:red_concrete", "fill -1 -45 33 1 -42 33 minecraft:sea_lantern",
                        "fill -14 -60 80 14 -41 84 minecraft:stone", "fill -10 -60 100 10 -36 105 minecraft:stone")) world.getServer().runCommand(command);
                if (!context.computeOnClient(client -> client.gui.hud.isHidden())) context.getInput().pressKey(options -> options.keyToggleGui);
                context.waitFor(client -> client.gui.hud.isHidden(), 600);
                context.waitFor(client -> client.level.getBlockState(new BlockPos(3, -41, 33)).is(Blocks.CONCRETE.red())
                        && client.level.getBlockState(new BlockPos(0, -43, 33)).is(Blocks.SEA_LANTERN)
                        && client.level.getBlockState(new BlockPos(0, -47, 30)).is(Blocks.WATER), 600);
                float clear = capture(context, world, "air-distant-terrain", -41, 0, 0, false).extinction();
                world.getServer().runCommand("weather rain");
                context.waitFor(client -> client.level.getRainLevel(1) > .95f && TerrainBridge.fog().exteriorExtinction() > clear, 2400);
                capture(context, world, "rain-distant-terrain", -41, 0, 0, false);
                world.getServer().runCommand("weather clear");
                context.waitFor(client -> client.level.getRainLevel(1) < .01f, 1200);
                capture(context, world, "bank-to-floor", -43, 1, 38, false);
                var air = capture(context, world, "air-to-bank", -44, 24.5, 0, false);
                var submerged = capture(context, world, "submerged-to-bank", -49, 28.5, -52, true);
                for (var reading : AtmosphericBankImage.verify(air.screenshot(), submerged.screenshot())) {
                    MCVulkanRTClient.LOG.info("ATMOSPHERIC_FOG_BANK_IMAGE_PASS {}", reading);
                }
                MCVulkanRTClient.LOG.info("ATMOSPHERIC_FOG_GAME_PASS");
            } finally { world.getServer().runOnServer(server -> server.halt(false)); }
        }
    }

    private record Capture(Path screenshot, float extinction) {}

    private static Capture capture(ClientGameTestContext context, TestSingleplayerContext world, String name, double y, double z, int pitch, boolean underwater) {
        world.getServer().runCommand("tp @a 0.5 " + y + " " + z + " 0 " + pitch);
        context.waitFor(client -> Math.abs(client.player.getZ() - z) < .01 && Math.abs(client.player.getY() - y) < .01
                && Math.abs(client.player.getXRot() - pitch) < .01 && client.player.isUnderWater() == underwater, 600);
        world.getConnection().waitForChunksRender(false, 2400);
        long before = context.computeOnClient(client -> TerrainRenderer.tracedFrames());
        context.waitFor(client -> {
            if (RenderStatus.current().mode() == RenderStatus.Mode.FALLBACK) throw new AssertionError(RenderStatus.current());
            return client.player.isUnderWater() == underwater && TerrainRenderer.tracedFrames() >= before + 4
                    && TerrainBridge.fog().exteriorExtinction() > 0;
        }, 7200);
        context.runOnClient(client -> {
            var camera = TerrainBridge.cameraFrame();
            var optical = TerrainBridge.snapshot().optics().resident().stream()
                    .filter(section -> section.x() == 0 && section.z() == 32)
                    .flatMap(section -> section.media().stream())
                    .map(mesh -> mesh.profileId() + ":" + mesh.rasterIndexCount()).toList();
            MCVulkanRTClient.LOG.info("ATMOSPHERIC_FOG_CAMERA view={} eye={},{},{} matrix={} opticsSections={}", name,
                    camera.x(), camera.y(), camera.z(), java.util.Arrays.toString(camera.cameraToWorld()), optical);
            MCVulkanRTClient.LOG.info("ATMOSPHERIC_FOG_DIELECTRIC view={} selectedSections/meshes={}", name,
                    top.ceroxe.mcvulkanrt.bridge.LiquidMedia.dielectricDiagnostics());
            DielectricSweepProbe.frame(name, 0);
        });
        Path screenshot;
        try {
            context.waitTicks(8);
            screenshot = context.takeScreenshot(name);
        } finally {
            context.runOnClient(client -> DielectricSweepProbe.clear());
        }
        var fog = context.computeOnClient(client -> TerrainBridge.fog());
        MCVulkanRTClient.LOG.info("ATMOSPHERIC_FOG_VIEW view={} extinction={} linearSource={},{},{}", name,
                fog.exteriorExtinction(), fog.exteriorRed(), fog.exteriorGreen(), fog.exteriorBlue());
        return new Capture(screenshot, fog.exteriorExtinction());
    }
}
