package top.ceroxe.mcvulkanrt;

import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.particles.ParticleTypes;
import top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Fixed-state visual regression; no FPS benchmark, frame history filter or altered particle lifetimes. */
final class LightingStabilityChecks {
    private LightingStabilityChecks() {}
    static void golemShadow(ClientGameTestContext context) {
        Path shadow=context.takeScreenshot("lighting-golem-real-shadow");
        Path control;
        try {
            System.setProperty("mcvulkanrt.featureGeometryDisabled","true");
            context.waitTicks(8);
            control=context.takeScreenshot("lighting-golem-without-rt-geometry-control");
        } finally {System.clearProperty("mcvulkanrt.featureGeometryDisabled");}
        context.waitTicks(8);
        try {
            var a=ImageIO.read(shadow.toFile());var b=ImageIO.read(control.toFile());int darker=0;
            // This fixed scene projects the shadow to the right of the stationary golem.
            // Its body ends before 65% width; this floor-only rectangle excludes the body and buttons.
            for(int y=a.getHeight()*48/100;y<a.getHeight()*57/100;y++) for(int x=a.getWidth()*65/100;x<a.getWidth()*83/100;x++) {
                int p=a.getRGB(x,y),q=b.getRGB(x,y);
                int delta=((q>>>16&255)+(q>>>8&255)+(q&255))-((p>>>16&255)+(p>>>8&255)+(p&255));
                if(delta>15)darker++;
            }
            if(darker<100)throw new AssertionError("Golem acceptance has no visible cast shadow: "+darker);
            MCVulkanRTClient.LOG.info("GOLEM_REAL_OCCLUSION_CONTROL: darkerFloorPixels={}, nativeGolemPresentInBoth=true",darker);
        } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
    }
    static void fixedSource(ClientGameTestContext context,int scene) {
        int[] low=null,high=null;int width=0,height=0,maxParticles=0;
        for(int sample=0;sample<16;sample++) {
            if(sample%3==0) context.runOnClient(client->{
                var type=scene==7?ParticleTypes.REVERSE_PORTAL:scene==6?ParticleTypes.SOUL_FIRE_FLAME:ParticleTypes.FLAME;
                // Native classes, native sizes, native lifetimes; provoke repeat births near the fixed emitter.
                for(int i=0;i<3;i++) client.particleEngine.createParticle(type,8.5+i*.04,65.7,12.5,0,0,0);
            });
            context.waitTicks(4);
            long before=TerrainRenderer.deliveredFrames();
            context.waitFor(client->{
                if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("Lighting stability RT fallback: "+RenderStatus.current());
                return RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE && TerrainRenderer.deliveredFrames()>before+2;
            },600);
            int[] count={0};context.runOnClient(client->count[0]=ClientDynamicLights.particleSources());maxParticles=Math.max(maxParticles,count[0]);
            Path path=context.takeScreenshot("lighting-steady-"+scene+"-"+sample);
            try {
                var image=ImageIO.read(path.toFile());
                if(low==null) {width=image.getWidth();height=image.getHeight();low=new int[width*height*3];high=new int[low.length];Arrays.fill(low,255);}
                if(width!=image.getWidth() || height!=image.getHeight()) throw new AssertionError("Acceptance extent changed during fixed camera capture");
                // Receiver floor and column only, below the emitter and above the hotbar.
                for(int y=height*65/100;y<height*88/100;y++) for(int x=width/10;x<width*9/10;x++) {
                    int rgb=image.getRGB(x,y),offset=(y*width+x)*3;
                    for(int channel=0;channel<3;channel++) {
                        int value=(rgb>>>(16-channel*8))&255;
                        low[offset+channel]=Math.min(low[offset+channel],value);high[offset+channel]=Math.max(high[offset+channel],value);
                    }
                }
            } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
        }
        int[] ranges=new int[low.length];int used=0;long total=0;int large=0;
        for(int i=0;i<low.length;i++) if(low[i]<=high[i]) {int range=high[i]-low[i];ranges[used++]=range;total+=range;if(range>12)large++;}
        Arrays.sort(ranges,0,used);double mean=total/(double)used;int p95=ranges[(int)(used*.95)];
        MCVulkanRTClient.LOG.info("FIXED_EMISSION_STABILITY: scene={}, samples=16, maxParticleSources={}, meanChannelRange={}, p95ChannelRange={}, channelRangeAbove12={}%, receiverOnly=true",scene,maxParticles,mean,p95,large*100.0/used);
        if(maxParticles==0) throw new AssertionError("Particle path was not exercised: "+scene);
        if(mean>3 || p95>8 || large>used/100) throw new AssertionError("Room-wide lighting flicker: scene="+scene+", mean="+mean+", p95="+p95+", large="+large);
    }
}
