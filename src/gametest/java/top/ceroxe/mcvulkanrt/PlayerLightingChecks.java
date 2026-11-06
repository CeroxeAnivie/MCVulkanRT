package top.ceroxe.mcvulkanrt;

import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Native model geometry in both perspectives, equipment, motion and role retirement. */
final class PlayerLightingChecks {
    static void run(ClientGameTestContext context) {
        context.runOnClient(client->{
            client.options.renderDistance().set(5);client.options.framerateLimit().set(90);
            client.options.enableVsync().set(false);client.options.vignette().set(false);
        });
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));creator.setSeed("20261027");
        }).create()) {
            try {
                world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("time set 9000");
                world.getServer().runCommand("gamemode creative @a");
                world.getServer().runOnServer(server->{
                    var level=server.overworld();var player=server.getPlayerList().getPlayers().getFirst();
                    for(var entity:level.getAllEntities()) if(entity!=player) entity.discard();
                    int x=player.blockPosition().getX(),z=player.blockPosition().getZ();
                    int y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
                    for(int dx=-8;dx<=8;dx++) for(int dz=-8;dz<=12;dz++)
                        level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),Blocks.QUARTZ_BLOCK.defaultBlockState());
                    player.teleportTo(level,x+.5,y,z+.5,Set.of(),0,25,true);
                });
                world.getConnection().waitForChunksRender();
                context.runOnClient(client->client.options.setCameraType(CameraType.FIRST_PERSON));
                ready(context);
                context.runOnClient(client->MCVulkanRTClient.LOG.info("PLAYER_CAPTURE_DIAGNOSTIC: extra={}, world={}, hand={}",ShadowEntityGeometry.capturedEntities(),TerrainRenderer.featureParts(),TerrainRenderer.handParts()));
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==1 && TerrainRenderer.featureParts()>0,200);
                context.takeScreenshot("lighting-player-first-person-body-shadow");
                world.getServer().runCommand("item replace entity @a armor.chest with minecraft:diamond_chestplate");
                world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:soul_torch");
                ready(context);
                context.takeScreenshot("lighting-player-first-person-equipment");
                for(var view:new CameraType[]{CameraType.THIRD_PERSON_BACK,CameraType.THIRD_PERSON_FRONT}) {
                    context.runOnClient(client->client.options.setCameraType(view));
                    ready(context);
                    context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0 && TerrainRenderer.featureParts()>0,200);
                    context.takeScreenshot("lighting-player-"+view.name().toLowerCase(java.util.Locale.ROOT));
                }
                context.runOnClient(client->client.options.setCameraType(CameraType.FIRST_PERSON));
                ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==1,200);
                // A captured body and an ACTIVE HUD alone do not prove that a held
                // light escapes the player's own shadow geometry onto the floor.
                world.getServer().runCommand("time set midnight");
                context.runOnClient(client->client.player.setXRot(65));
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");ready(context);
                var heldOff=context.takeScreenshot("lighting-player-held-source-disabled");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");context.waitTicks(5);ready(context);
                var heldOn=context.takeScreenshot("lighting-player-held-source-restored");
                ColoredLightGameTest.compareAddedLight(heldOff,heldOn,true);
                world.getServer().runCommand("gamemode spectator @a");
                ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0,200);
                MCVulkanRTClient.LOG.info("PLAYER_PERSPECTIVE_EQUIPMENT_ROLE_RETIRE_OK: {}",RenderStatus.current());
            } finally {
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");
                world.getServer().runOnServer(server->server.halt(false));
            }
        }
    }
    private static void ready(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("Player lighting fell back");
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+6;
        },600);
    }
}
