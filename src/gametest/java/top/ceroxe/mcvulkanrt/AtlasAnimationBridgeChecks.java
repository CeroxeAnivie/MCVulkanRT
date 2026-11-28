package top.ceroxe.mcvulkanrt;

import java.util.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.bridge.SpritePixels;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;
import top.ceroxe.mcvulkanrt.lighting.EmissionColors;

/** Actual game/Sponge contract check. Plain JUnit intentionally cannot claim this coverage. */
final class AtlasAnimationBridgeChecks {
    private static final class Probe {
        final TextureAtlasSprite sprite;final SpritePixels pixels;long revision;byte[] alpha;
        Probe(TextureAtlasSprite sprite,SpritePixels pixels,byte[] alpha){this.sprite=sprite;this.pixels=pixels;this.alpha=alpha;revision=pixels.mcvulkanrt$revision();}
    }
    static void run(ClientGameTestContext context){
        try(var world=context.worldBuilder().create()){
            try {
                verify(context,world);
            } finally {
                // Stop the integrated server before Fabric disconnects a parked client.
                world.getServer().runOnServer(server -> server.halt(false));
            }
        }
    }
    private static void verify(ClientGameTestContext context,net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext world){
            world.getConnection().waitForChunksRender();var probes=new ArrayList<Probe>();int[] counts=new int[4];
            context.runOnClient(client->{
                var nativeAtlas=BlockAtlas.get(client);
                if(!(nativeAtlas instanceof TextureAtlasAccessor access))throw new AssertionError("TextureAtlas accessor was not applied by Sponge");
                for(var sprite:access.mcvulkanrt$sprites()){
                    if(!((Object)sprite.contents() instanceof SpritePixels pixels))throw new AssertionError("SpritePixels stable bridge was not mixed into "+sprite.contents().name());
                    counts[0]++;var image=pixels.mcvulkanrt$image();if(image==null||image.isClosed())throw new AssertionError("Borrowed sprite image is not live");
                    if(!sprite.isAnimated()||sprite.transparency().isOpaque())continue;
                    int size=Math.multiplyExact(Math.multiplyExact(sprite.contents().width(),sprite.contents().height()),4);
                    byte[] alpha=new byte[size];Arrays.fill(alpha,(byte)255);pixels.mcvulkanrt$writeRgba(sprite.contents().width(),sprite.contents().height(),false,alpha);
                    probes.add(new Probe(sprite,pixels,alpha));
                    // Exercises the exact call site that formerly loaded the abstract mixin class.
                    EmissionColors.sprite(sprite);
                }
                if(probes.isEmpty())throw new AssertionError("Bridge fixture requires at least one native animated cutout sprite; no test was skipped");
            });
            for(int tick=0;tick<40;tick++){
                context.waitTicks(1);
                context.runOnClient(client->{for(var probe:probes){
                    long revision=probe.pixels.mcvulkanrt$revision();if(revision!=probe.revision){counts[1]++;probe.revision=revision;}
                    byte[] next=probe.alpha.clone();
                    boolean changed=probe.pixels.mcvulkanrt$writeRgba(probe.sprite.contents().width(),probe.sprite.contents().height(),false,next);
                    boolean different=false;for(int offset=3;offset<next.length;offset+=4)if(next[offset]!=probe.alpha[offset]){different=true;break;}
                    if(changed!=different)throw new AssertionError("Opacity writer dirty result disagrees with the exact bytes");
                    if(different)counts[2]++;probe.alpha=next;
                    for(int offset=0;offset<next.length;offset+=4)if(next[offset]!=(byte)255||next[offset+1]!=(byte)255||next[offset+2]!=(byte)255)
                        throw new AssertionError("Opacity-only bridge changed unconsumed RGB");
                    if(changed)counts[3]++;
                }});
            }
            if(counts[1]==0)throw new AssertionError("Actual native atlas animation clock never advanced");
            if(counts[2]==0)throw new AssertionError("Actual animated cutout alpha never changed; bridge fixture did not exercise animation holes");
            MCVulkanRTClient.LOG.info("ATLAS_SPONGE_BRIDGE_RUNTIME_OK sprites={} animatedCutout={} revisionChanges={} alphaChanges={} writerChanges={}",counts[0],probes.size(),counts[1],counts[2],counts[3]);
    }
}
