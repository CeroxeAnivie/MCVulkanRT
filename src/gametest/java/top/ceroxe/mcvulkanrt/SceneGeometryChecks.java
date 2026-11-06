package top.ceroxe.mcvulkanrt;

import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;

/** Focused functional checks. No benchmark, automatic human-client shutdown or player-save mutation. */
final class SceneGeometryChecks {
    private SceneGeometryChecks() {}
    static void run(ClientGameTestContext context) {
        context.runOnClient(client->{
            client.options.framerateLimit().set(260); client.options.enableVsync().set(false);
            client.options.renderDistance().set(5); client.options.vignette().set(false);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
        });
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat)); creator.setSeed("20261026");
        }).create()) {
            try {
            int[] origin=new int[3];
            world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
            world.getServer().runCommand("gamerule minecraft:advance_time false");
            world.getServer().runCommand("gamerule minecraft:entity_drops false");
            world.getServer().runCommand("gamerule minecraft:mob_drops false");
            world.getServer().runCommand("time set midnight");
            world.getServer().runCommand("gamemode spectator @a");
            world.getServer().runOnServer(server->{
                var level=server.overworld(); var player=server.getPlayerList().getPlayers().getFirst();
                for(var entity:level.getAllEntities()) if(entity!=player) entity.discard();
                int x=player.blockPosition().getX(),z=player.blockPosition().getZ();
                int y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z); origin[0]=x;origin[1]=y;origin[2]=z;
                for(int dx=0;dx<=20;dx++) for(int dz=0;dz<=20;dz++) {
                    level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.WHITE).defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x+dx,y+8,z+dz),Blocks.STONE.defaultBlockState());
                }
                level.setBlockAndUpdate(new BlockPos(x+6,y,z+11),Blocks.GLOWSTONE.defaultBlockState());
                player.teleportTo(level,x+10.5,y+4,z+2.5,Set.of(),0,20,true);
            });
            world.getConnection().waitForChunksRender();
            context.runOnClient(client->{client.player.setYRot(0);client.player.setXRot(20);});
            waitFrames(context);
            int x=origin[0],y=origin[1],z=origin[2];
            context.waitFor(client->ClientBlockLights.pendingChunks()==0,600);
            int[] baseline={0}; context.runOnClient(client->baseline[0]=TerrainRenderer.featureParts());
            world.getServer().runCommand("summon armor_stand "+(x+10.5)+" "+y+" "+(z+11.5)+" {Tags:[\"posedGeometry\"],NoGravity:1b,ShowArms:1b,NoBasePlate:1b}");
            context.waitFor(client->TerrainRenderer.featureParts()>baseline[0],200);
            waitFrames(context);
            var first=new TerrainRenderer.FeatureBounds[1]; context.runOnClient(client->{
                first[0]=TerrainRenderer.featureBounds();
                if(first[0].minX()<x+9 || first[0].maxX()>x+12 || first[0].minY()<y-.1 || first[0].maxY()>y+3)
                    throw new AssertionError("Feature geometry is not world-aligned: "+first[0]);
                MCVulkanRTClient.LOG.info("ENTITY_WORLD_ALIGNMENT_OK: {}",first[0]);
            });
            context.takeScreenshot("lighting-entity-receiver-and-occluder");
            world.getServer().runCommand("data merge entity @e[tag=posedGeometry,limit=1] {Pose:{Head:[35f,15f,0f],LeftArm:[0f,0f,65f]}}");
            context.waitFor(client->TerrainRenderer.featureBounds().geometryHash()!=first[0].geometryHash(),200);
            world.getServer().runCommand("tp @e[tag=posedGeometry] "+(x+13.5)+" "+y+" "+(z+11.5));
            context.waitFor(client->TerrainRenderer.featureBounds().minX()>first[0].minX()+2,200);
            context.takeScreenshot("lighting-entity-pose-and-movement");
            world.getServer().runOnServer(server->{for(var entity:server.overworld().getAllEntities()) if(entity.entityTags().contains("posedGeometry")) entity.discard();});
            context.waitFor(client->TerrainRenderer.featureParts()==baseline[0],200);
            world.getServer().runOnServer(server->server.overworld().setBlockAndUpdate(new BlockPos(x+10,y,z+11),Blocks.CHEST.defaultBlockState()));
            context.waitFor(client->TerrainRenderer.featureParts()>baseline[0],200);
            context.takeScreenshot("lighting-block-entity-geometry");
            world.getServer().runOnServer(server->server.overworld().setBlockAndUpdate(new BlockPos(x+10,y,z+11),Blocks.AIR.defaultBlockState()));
            context.waitFor(client->TerrainRenderer.featureParts()==baseline[0],200);
            MCVulkanRTClient.LOG.info("ENTITY_POSE_MOVE_RETIRE_AND_BLOCK_ENTITY_GEOMETRY_OK");
            waitFrames(context);
            MCVulkanRTClient.LOG.info("WORLD_FUNCTIONAL_OK: {}",RenderStatus.current());
            } finally {
                // Exit the integrated server on its own test phase before the client disconnects.
                // Otherwise Fabric's deterministic Phaser and executeBlocking wait on each other.
                world.getServer().runOnServer(server->server.halt(false));
            }
        }
    }
    private static void waitFrames(ClientGameTestContext context) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("RT fell back: "+RenderStatus.current());
            return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+5;
        },600);
    }
}
