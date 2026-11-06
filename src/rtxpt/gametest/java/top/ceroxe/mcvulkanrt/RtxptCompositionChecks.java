package top.ceroxe.mcvulkanrt;

import java.nio.file.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.diagnostics.*;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.rtxpt.MinecraftRtxptSession;

/** Same-frame pixel evidence from the real MC sky and the actual shared-frame compositor. */
final class RtxptCompositionChecks {
    static void verify(ClientGameTestContext context) {
        float[] pose=new float[2];
        context.runOnClient(client -> {pose[0]=client.player.getYRot();pose[1]=client.player.getXRot();});
        var surface=probe(context,"world");
        if(surface.skyPixels()<1000 || surface.surfacePixels()<1000 || surface.partialPixels()==0 || surface.maximumError()>1)
            throw new AssertionError("Native sky/RT surface coverage failed: "+surface);
        context.runOnClient(client -> {
            var e=TerrainBridge.environment();
            client.player.setYRot((float)Math.toDegrees(Math.atan2(e.sunDirectionX(),-e.sunDirectionZ())));
            client.player.setXRot((float)-Math.toDegrees(Math.asin(-e.sunDirectionY())));
        });
        frames(context,40);
        var sun=probe(context,"sun");
        if(sun.skyPixels()<1000 || sun.maximumError()>1) throw new AssertionError("Native celestial background was overwritten: "+sun);
        try {
            var image=javax.imageio.ImageIO.read(sun.directory().resolve("mc-sky.png").toFile());
            int white=0;
            for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++) {
                int rgb=image.getRGB(x,y);
                if(((rgb>>>16)&255)>220 && ((rgb>>>8)&255)>220 && (rgb&255)>220) white++;
            }
            if(white<16) throw new AssertionError("The MC sky reference did not contain a visible sun: "+white);
            MCVulkanRTClient.LOG.info("MCVULKANRT_SKY_705_OK: world={}, sun={}, nativeSunPixels={}; explicit readback excluded from timed windows",surface,sun,white);
        } catch(java.io.IOException failure) {throw new java.io.UncheckedIOException(failure);}
        context.runOnClient(client -> {client.player.setYRot(pose[0]);client.player.setXRot(pose[1]);});
        frames(context,40);
    }
    private static RtxptPresenter.CompositionProbe probe(ClientGameTestContext context,String label) {
        var presenter=new RtxptPresenter[1];
        context.runOnClient(client -> {
            presenter[0]=presenter();
            presenter[0].requestProbe(Path.of("diagnostics/sky-705",java.time.LocalDateTime.now()
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))+"-"+label).toAbsolutePath());
        });
        context.waitFor(client -> presenter[0].probeResult()!=null,1200);
        return presenter[0].probeResult();
    }
    static void verifyDisabled() {
        if(RenderCosts.enabled() || CostRecording.running() || session().renderer().diagnostics().frameGpuTiming().enabled())
            throw new AssertionError("Disabled diagnostics still collect CPU/JFR/provider GPU timing");
        if(session().diagnostics().diagnosticGpuSnapshot().enabled())
            throw new AssertionError("Disabled diagnostics still submit native command-scope GPU queries");
    }
    static void verifyControls(ClientGameTestContext context) {
        Path original=RenderCosts.directory();
        context.runOnClient(client -> RenderCosts.enabled(false));
        context.waitFor(client -> !RenderCosts.enabled(),200);
        // The CPU switch applies at frame start; the provider is replaced before the next
        // world composition. Observe delivered frames from that replacement before checking it.
        frames(context,2);
        context.runOnClient(client -> verifyDisabled());
        int[] nativeCount={0};
        context.runOnClient(client -> nativeCount[0]=session().diagnostics().diagnosticSnapshot().events().size());
        long size=size(original);
        frames(context,24);
        context.runOnClient(client -> {
            if(session().diagnostics().diagnosticSnapshot().events().size()!=nativeCount[0])
                throw new AssertionError("Disabled diagnostics still record native CPU events");
        });
        if(size(original)!=size) throw new AssertionError("Diagnostic output grew after disabling and draining");
        context.runOnClient(client -> {RenderCosts.level(RenderCosts.Level.SUMMARY);RenderCosts.enabled(true);});
        context.waitFor(client -> RenderCosts.enabled() && RenderCosts.level()==RenderCosts.Level.SUMMARY,200);
        frames(context,8);
        context.runOnClient(client -> {
            if(CostRecording.running()) throw new AssertionError("Summary mode retained deep JFR capture");
            RenderCosts.level(RenderCosts.Level.DEEP);
        });
        context.waitFor(client -> RenderCosts.deep() && CostRecording.running(),200);
        frames(context,8);
        MCVulkanRTClient.LOG.info("MCVULKANRT_DIAGNOSTIC_CONTROL_OK: disabled CPU/CSV/JFR/provider GPU, bytes stable={}, summary/deep resumed",size);
    }
    private static long size(Path directory) {
        try(var files=Files.walk(directory)) {return files.filter(Files::isRegularFile).mapToLong(path -> {
            try{return Files.size(path);}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        }).sum();}catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    private static Object read(Class<?> type,Object owner,String name) {
        try {var field=type.getDeclaredField(name);field.setAccessible(true);return field.get(owner);}
        catch(ReflectiveOperationException failure){throw new IllegalStateException(failure);}
    }
    private static TerrainRenderer sink(){return (TerrainRenderer)read(TerrainBridge.class,null,"sink");}
    private static RtxptPresenter presenter(){return (RtxptPresenter)read(TerrainRenderer.class,sink(),"presenter");}
    private static MinecraftRtxptSession session(){return (MinecraftRtxptSession)read(TerrainRenderer.class,sink(),"session");}
    private static void frames(ClientGameTestContext context,int count) {
        long start=TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("RT delivery failed");
            return TerrainRenderer.deliveredFrames()>=start+count;
        },1200);
    }
}
