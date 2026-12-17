package top.ceroxe.mcvulkanrt;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.particles.ParticleTypes;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Exercises moving and resident light capture without depending on native first-frame warmup. */
final class EmissionSourceStressGameTest {
    private EmissionSourceStressGameTest() {}

    static void run(ClientGameTestContext context) {
        try (var world=context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            int[] origin=new int[3];
            world.getServer().runCommand("gamerule minecraft:advance_time false");
            world.getServer().runOnServer(server->{
                var player=server.getPlayerList().getPlayers().getFirst();
                origin[0]=player.blockPosition().getX();
                origin[1]=server.overworld().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,origin[0],player.blockPosition().getZ());
                origin[2]=player.blockPosition().getZ();
            });
            int x=origin[0],y=origin[1],z=origin[2];
            context.runOnClient(client->{
                client.options.framerateLimit().set(120);
                client.options.enableVsync().set(false);
            });
            stage(context,world,x,y,z,"low",16,4,8,8);
            stage(context,world,x,y,z,"medium",48,8,32,40);
            stage(context,world,x,y,z,"high",192,16,64,240);
            world.getServer().runCommand("kill @e[tag=v4stress]");
            world.getServer().runCommand("fill "+(x+2)+" "+(y-1)+" "+(z+2)+" "+(x+17)+" "+(y-1)+" "+(z+17)+" minecraft:white_concrete");
            context.runOnClient(client->client.particleEngine.clearParticles());
            MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_ALL_TIERS_OK: RT={}, deliveredFrames={}",RenderStatus.current(),TerrainRenderer.deliveredFrames());
        }
    }

    private static void stage(ClientGameTestContext context,TestSingleplayerContext world,int x,int y,int z,
                              String tier,int blazes,int wardens,int blocks,int particleCount) {
        world.getServer().runCommand("kill @e[tag=v4stress]");
        world.getServer().runCommand("fill "+(x+2)+" "+(y-1)+" "+(z+2)+" "+(x+17)+" "+(y-1)+" "+(z+17)+" minecraft:white_concrete");
        context.runOnClient(client->client.particleEngine.clearParticles());
        world.getServer().runOnServer(server->{
            for(int i=0;i<blazes+wardens;i++){
                int dx=3+i%12,dz=3+(i/12%12);
                String kind=i<blazes?"blaze":"warden";
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "summon minecraft:"+kind+" "+(x+dx)+" "+(y+1)+" "+(z+dz)+" {Tags:[\"v4stress\"],NoAI:1b,NoGravity:1b}");
            }
            for(int i=0;i<blocks;i++){
                int dx=2+i%16,dz=2+i/16;
                server.overworld().setBlockAndUpdate(new BlockPos(x+dx,y-1,z+dz),Blocks.SEA_LANTERN.defaultBlockState());
            }
        });
        context.runOnClient(client->{
            for(int i=0;i<particleCount;i++){
                double px=x+3+i%12,pz=z+3+(i/12%12),py=y+1+(i%4)*.2;
                var particle=switch(i%4){
                    case 0 -> client.particleEngine.createParticle(ParticleTypes.SOUL_FIRE_FLAME,px,py,pz,0,0,0);
                    case 1 -> client.particleEngine.createParticle(ParticleTypes.ELECTRIC_SPARK,px,py,pz,0,0,0);
                    case 2 -> client.particleEngine.createParticle(ParticleTypes.FIREWORK,px,py,pz,0,0,0);
                    default -> client.particleEngine.createParticle(ParticleTypes.GLOW,px,py,pz,0,0,0);
                };
                if(particle!=null)particle.setLifetime(200);
            }
        });
        context.waitTicks(20);
        long[] samples=new long[120];
        context.runOnClient(client->{
            int minX=(x-32)>>4,maxX=(x+48)>>4,minY=(y-16)>>4,maxY=(y+16)>>4,minZ=(z-32)>>4,maxZ=(z+48)>>4;
            var range=new top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange(minX,minY,minZ,maxX,maxY,maxZ);
            for(int i=0;i<samples.length;i++){
                long begin=System.nanoTime();ClientDynamicLights.capture(range);samples[i]=System.nanoTime()-begin;
            }
            java.util.Arrays.sort(samples);
            double mean=java.util.Arrays.stream(samples).average().orElse(0)/1_000_000.0;
            int actualEntities=ClientDynamicLights.entitySources();
            int actualParticles=ClientDynamicLights.particleSources();
            int actualBlocks=ClientBlockLights.index().sourceCount();
            // Wardens remain in the mixed scene, but have no vanilla emissive dynamic-light state.
            if(actualEntities!=blazes || actualParticles!=particleCount || actualBlocks!=blocks)
                throw new AssertionError("Unexpected emission source counts at "+tier+": entities="+actualEntities
                        +" (expected blaze sources="+blazes+"; wardens="+wardens+"), particles="+actualParticles
                        +" (expected "+particleCount+"), blocks="+actualBlocks+" (expected "+blocks+")");
            if(ClientDynamicLights.rejectedSources()!=0)
                throw new AssertionError("Rejected light sources at "+tier+": "+ClientDynamicLights.rejectedSources());
            MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_CAPTURE: tier={}, entities={}, items={}, layers={}, particles={}, blockSources={}, p50Ms={}, p95Ms={}, maxMs={}, meanMs={}, rejected={}",
                    tier,ClientDynamicLights.entitySources(),ClientDynamicLights.itemSources(),ClientDynamicLights.layerSources(),ClientDynamicLights.particleSources(),
                    ClientBlockLights.index().sourceCount(),samples[60]/1_000_000.0,samples[113]/1_000_000.0,samples[119]/1_000_000.0,mean,ClientDynamicLights.rejectedSources());
        });
        long begin=System.nanoTime();context.waitTicks(200);long elapsed=System.nanoTime()-begin;
        MCVulkanRTClient.LOG.info("EMISSION_SOURCE_STRESS_WINDOW: tier={}, ticks=200, wallSeconds={}, entitySources={}, particleSources={}, blockSources={}",
                tier,elapsed/1e9,ClientDynamicLights.entitySources(),ClientDynamicLights.particleSources(),ClientBlockLights.index().sourceCount());
    }
}
