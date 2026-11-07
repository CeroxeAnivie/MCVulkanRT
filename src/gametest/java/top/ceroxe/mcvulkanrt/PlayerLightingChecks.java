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
            client.options.renderDistance().set(5);client.options.framerateLimit().set(260);
            client.options.enableVsync().set(false);client.options.vignette().set(false);
            client.options.entityShadows().set(true);client.options.bobView().set(false);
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
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==1 && TerrainRenderer.featureParts()>0
                        && TerrainRenderer.featureShadowParts()>0,200);
                context.takeScreenshot("lighting-player-first-person-body-shadow");
                world.getServer().runCommand("item replace entity @a armor.chest with minecraft:diamond_chestplate");
                world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:soul_torch");
                ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0 && TerrainRenderer.featureShadowParts()==0,200);
                context.takeScreenshot("lighting-player-first-person-equipment");
                for(var view:new CameraType[]{CameraType.THIRD_PERSON_BACK,CameraType.THIRD_PERSON_FRONT}) {
                    context.runOnClient(client->client.options.setCameraType(view));
                    ready(context);
                    context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0 && TerrainRenderer.featureParts()>0
                            && TerrainRenderer.featureShadowParts()==0 && PlayerShadowPolicy.suppressedNativeShadows()>0,200);
                    if(view==CameraType.THIRD_PERSON_BACK) {
                        System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");ready(context);
                        var dayOff=context.takeScreenshot("lighting-player-day-held-disabled");
                        System.clearProperty("mcvulkanrt.dynamicLightsDisabled");context.waitTicks(5);ready(context);
                        var dayOn=context.takeScreenshot("lighting-player-day-held-restored");
                        measureOpenFloor(dayOff,dayOn,"day-third-person",.2,.4);
                    }
                    context.takeScreenshot("lighting-player-"+view.name().toLowerCase(java.util.Locale.ROOT));
                }
                context.runOnClient(client->client.options.setCameraType(CameraType.FIRST_PERSON));
                ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0 && TerrainRenderer.featureShadowParts()==0,200);
                // A captured body and an ACTIVE HUD alone do not prove that a held
                // light escapes the player's own shadow geometry onto the floor.
                world.getServer().runCommand("time set midnight");
                context.runOnClient(client->client.player.setXRot(65));
                context.waitFor(client->TerrainBridge.environment().sunIntensity()==0
                        && top.ceroxe.mcvulkanrt.lighting.ClientBlockLights.pendingChunks()==0,600);
                context.waitTicks(40);
                System.setProperty("mcvulkanrt.dynamicLightsDisabled","true");ready(context);
                var heldOff=context.takeScreenshot("lighting-player-held-source-disabled");
                System.clearProperty("mcvulkanrt.dynamicLightsDisabled");context.waitTicks(5);ready(context);
                var heldOn=context.takeScreenshot("lighting-player-held-source-restored");
                measureOpenFloor(heldOff,heldOn,"night-first-person",.2,.65);
                world.getServer().runCommand("item replace entity @a weapon.offhand with minecraft:torch");
                world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:air");
                context.waitTicks(5);ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0 && TerrainRenderer.featureShadowParts()==0,200);
                context.takeScreenshot("lighting-player-offhand-no-self-shadow");
                world.getServer().runOnServer(server->{
                    var player=server.getPlayerList().getPlayers().getFirst();
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                            "summon minecraft:pig "+player.getX()+" "+player.getY()+" "+(player.getZ()+3)+" {Tags:[\"shadowControl\"],NoAI:1b}");
                });
                ready(context);
                context.waitFor(client->TerrainRenderer.featureShadowParts()>0,200);
                world.getServer().runCommand("kill @e[tag=shadowControl]");
                world.getServer().runCommand("item replace entity @a weapon.offhand with minecraft:air");
                context.waitTicks(5);ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==1 && TerrainRenderer.featureShadowParts()>0,200);
                context.takeScreenshot("lighting-player-empty-hands-shadow-restored");
                MCVulkanRTClient.LOG.info("PLAYER_HELD_SHADOW_POLICY_OK: firstPerson=true, thirdPersonFront=true, thirdPersonBack=true, offhand=true, otherEntityCaster=true, emptyHandsRestored=true");
                world.getServer().runCommand("gamemode spectator @a");
                ready(context);
                context.waitFor(client->ShadowEntityGeometry.capturedEntities()==0,200);
                MCVulkanRTClient.LOG.info("PLAYER_PERSPECTIVE_EQUIPMENT_ROLE_RETIRE_OK: {}",RenderStatus.current());
                ColoredLightGameTest.compareAddedLight(heldOff,heldOn,true);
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
    private static void measureOpenFloor(java.nio.file.Path before,java.nio.file.Path after,String name,double left,double right) {
        try {
            var a=javax.imageio.ImageIO.read(before.toFile());var b=javax.imageio.ImageIO.read(after.toFile());
            long pixels=0,clipped=0;double base=0,lit=0,baseEdges=0,litEdges=0;
            for(int y=(int)(a.getHeight()*.62);y<(int)(a.getHeight()*.76);y++)
                for(int x=(int)(a.getWidth()*left);x<(int)(a.getWidth()*right);x++) {
                    int p=a.getRGB(x,y),q=b.getRGB(x,y);
                    int pr=p>>>16&255,pg=p>>>8&255,pb=p&255,qr=q>>>16&255,qg=q>>>8&255,qb=q&255;
                    if(Math.max(qr,Math.max(qg,qb))>=254 && Math.max(pr,Math.max(pg,pb))<250) clipped++;
                    base+=(pr+pg+pb)/3.0;lit+=(qr+qg+qb)/3.0;pixels++;
                    if(x>(int)(a.getWidth()*left)) {
                        int previous=a.getRGB(x-1,y),next=b.getRGB(x-1,y);
                        for(int shift:new int[]{16,8,0}) {
                            int d=(p>>>shift&255)-(previous>>>shift&255);
                            if(Math.abs(d)>2) {baseEdges+=Math.abs(d);litEdges+=Math.signum(d)*((q>>>shift&255)-(next>>>shift&255));}
                        }
                    }
                }
            double contrast=baseEdges==0?0:litEdges/baseEdges;
            MCVulkanRTClient.LOG.info("PLAYER_OPEN_FLOOR_BRIGHTNESS: name={}, pixels={}, baseMean={}, litMean={}, newlyClipped={}, textureContrastRatio={}, sunIntensity={}",
                    name,pixels,base/pixels,lit/pixels,clipped,contrast,TerrainBridge.environment().sunIntensity());
            if(clipped>0)throw new AssertionError("Held light clips open floor: "+name+", pixels="+clipped);
            if(name.startsWith("day-")) {
                // Already sunlit white terrain must not acquire the held source's
                // bright polygon. A no-clipping check alone missed this regression.
                if(lit-base>pixels)throw new AssertionError("Held light whitens sunlit floor: "+name+", added="+(lit-base)/pixels);
                if(contrast<.95)throw new AssertionError("Held light washes sunlit floor texture: "+name+", contrast="+contrast);
            } else {
                if(lit-base<3*pixels)throw new AssertionError("Held light no longer illuminates open floor: "+name);
                if(contrast<.35)throw new AssertionError("Held light erases floor texture: "+name+", contrast="+contrast);
            }
        } catch(java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
}
