package top.ceroxe.mcvulkanrt;

import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import top.ceroxe.mcvulkanrt.medium.MediumWorld;
import top.ceroxe.mcvulkanrt.renderer.*;

/** Fresh medium scene: solid/liquid contrast, a flowing surface, waterlogged voids, perspectives and mutations. */
final class LabelledMediumChecks {
    static void run(ClientGameTestContext context) {
        String previousReuse=System.getProperty("mcvulkanrt.disableMaskReuse");
        System.setProperty("mcvulkanrt.disableMaskReuse","true");
        context.runOnClient(client->{
            client.options.renderDistance().set(5);client.options.framerateLimit().set(180);
            client.options.enableVsync().set(false);client.options.vignette().set(false);
            client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
        });
        try(var world=context.worldBuilder().adjustSettings(creator->{
            var flat=creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
            creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(flat));creator.setSeed("20261027");
        }).create()) {
            try {
                world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
                world.getServer().runCommand("gamerule minecraft:advance_time false");
                world.getServer().runCommand("gamerule minecraft:advance_weather false");
                world.getServer().runCommand("time set 9000");world.getServer().runCommand("weather clear");
                world.getServer().runCommand("gamemode creative @a");
                int[] origin=new int[3];
                world.getServer().runOnServer(server->{
                    var level=server.overworld();var player=server.getPlayerList().getPlayers().getFirst();
                    int x=player.blockPosition().getX(),z=player.blockPosition().getZ(),y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
                    origin[0]=x;origin[1]=y;origin[2]=z;
                    for(int dx=-12;dx<=12;dx++) for(int dz=-8;dz<=15;dz++) {
                        level.setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),((dx+dz)&1)==0?Blocks.QUARTZ_BLOCK.defaultBlockState():Blocks.CONCRETE.pick(DyeColor.RED).defaultBlockState());
                        for(int dy=0;dy<7;dy++) level.setBlockAndUpdate(new BlockPos(x+dx,y+dy,z+dz),Blocks.AIR.defaultBlockState());
                    }
                    for(int dx=-8;dx<=8;dx++) for(int dz=2;dz<=11;dz++) {
                        var pos=new BlockPos(x+dx,y,z+dz);
                        if(dx<0) {
                            for(int depth=0;depth<3;depth++) level.setBlockAndUpdate(pos.above(depth),Blocks.WATER.defaultBlockState());
                        } else if(dx>1) {
                            for(int depth=0;depth<3;depth++) level.setBlockAndUpdate(pos.above(depth),dx<5?Blocks.GLASS.defaultBlockState():Blocks.STAINED_GLASS.pick(DyeColor.BLUE).defaultBlockState());
                        }
                    }
                    for(int dz=3;dz<10;dz++) level.setBlockAndUpdate(new BlockPos(x-4,y+1,z+dz),Blocks.GLASS.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x-2,y+2,z+2),Blocks.GLASS_PANE.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED,true));
                    level.setBlockAndUpdate(new BlockPos(x-9,y+4,z+6),Blocks.WATER.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x+1,y,z+5),Blocks.SOUL_LANTERN.defaultBlockState());
                    player.getAbilities().flying=true;player.onUpdateAbilities();
                    player.teleportTo(level,x+.5,y+5,z-5.5,Set.of(),0,22,true);
                });
                world.getConnection().waitForChunksRender();
                atPosition(context,origin[0]+.5,origin[1]+5,origin[2]-5.5);ready(context);
                context.takeScreenshot("v8-medium-solid-liquid-overview");
                world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:soul_torch");
                for(var perspective:new CameraType[]{CameraType.FIRST_PERSON,CameraType.THIRD_PERSON_BACK,CameraType.THIRD_PERSON_FRONT}) {
                    context.runOnClient(client->client.options.setCameraType(perspective));context.waitTicks(2);ready(context);
                    context.takeScreenshot("v8-medium-"+perspective.name().toLowerCase(java.util.Locale.ROOT));
                }
                context.runOnClient(client->client.options.setCameraType(CameraType.FIRST_PERSON));
                world.getServer().runOnServer(server->{
                    var player=server.getPlayerList().getPlayers().getFirst();
                    player.teleportTo(server.overworld(),origin[0]-6.5,origin[1]+.1,origin[2]+7.5,Set.of(),-90,0,true);
                });
                atPosition(context,origin[0]-6.5,origin[1]+.1,origin[2]+7.5);
                ready(context);context.takeScreenshot("v8-medium-underwater-through-glass");
                long oldRevision=MediumWorld.revision();
                world.getServer().runOnServer(server->server.overworld().setBlockAndUpdate(new BlockPos(origin[0]-4,origin[1]+1,origin[2]+7),Blocks.AIR.defaultBlockState()));
                context.waitFor(client->MediumWorld.revision()>oldRevision&&MediumWorld.ready(),2400);ready(context);
                context.takeScreenshot("v8-medium-nested-boundary-mutated");
                var previous=LightingQuality.current();
                context.runOnClient(client->LightingQuality.update(value->value.withMediumTransport(value.mediumTransport().withOpticalSamples(2).withScatteringSteps(12))));
                ready(context);context.runOnClient(client->LightingQuality.set(previous));
                world.getServer().runCommand("weather rain");context.waitTicks(100);ready(context);
                context.takeScreenshot("v8-medium-rain-and-liquid");
                MCVulkanRTClient.LOG.info("LABELLED_MEDIUM_CLIENT_OK: labelledSpace,liquidSolid,flow,waterlogged,insideCamera,perspectives,heldLight,mutation,rain,dynamicQuality");
            } finally {world.getServer().runOnServer(server->server.halt(false));}
        } finally {
            if(previousReuse==null) System.clearProperty("mcvulkanrt.disableMaskReuse");else System.setProperty("mcvulkanrt.disableMaskReuse",previousReuse);
        }
    }
    private static void atPosition(ClientGameTestContext context,double x,double y,double z) {
        context.waitFor(client->client.player!=null&&client.player.distanceToSqr(x,y,z)<.04,600);
        context.waitTicks(2);
    }
    private static void ready(ClientGameTestContext context) {
        long before=TerrainRenderer.tracedFrames();
        context.waitFor(client->{
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("Medium rendering fell back");
            return MediumWorld.ready()&&RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE&&TerrainRenderer.tracedFrames()>before+6;
        },72000);
    }
}
