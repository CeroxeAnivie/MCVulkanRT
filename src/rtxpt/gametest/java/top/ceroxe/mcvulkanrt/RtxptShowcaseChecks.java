package top.ceroxe.mcvulkanrt;

import java.nio.file.*;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.benchmark.RealtimeWindow;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.lighting.LightSources;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** Explicit synthetic RGB lights in an isolated acceptance world; never installed in normal play. */
final class RtxptShowcaseChecks {
    private static final int[] COLORS={0xff1010,0x10ff10,0x1010ff,0xffffff,0x10ffff,0xff10ff,0xffa010};
    private static final String[] NAMES={"red","green","blue","white","cyan","magenta","amber"};
    private RtxptShowcaseChecks() {}
    static void run(ClientGameTestContext context,double[] o,Consumer<String> command) {
        int[] selection={7};
        boolean[] right={false};
        System.setProperty("mcvulkanrt.blockLightsDisabled","true");
        AutoCloseable[] registration={null};
        context.runOnClient(client -> registration[0]=LightSources.register((level,partialTick,lights) -> {
            if(selection[0]==8) return;
            if(selection[0]==9) {
                lights.add(o[0]+(right[0]?3.5:-3.5),o[1]+3.5,o[2]+6,15,0xffffff,0);
                return;
            }
            for(int i=0;i<COLORS.length;i++) if(selection[0]==7 || selection[0]==i)
                lights.add(o[0]-4+i*1.3,o[1]+2.5,o[2]+9,10,COLORS[i],0);
        }));
        String mode=System.getProperty("mcvulkanrt.reconstruction","rr");
        try {
            command.accept("time set midnight");
            frames(context,96);
            RenderStatus.demonstration("7.0.5 验收灯：红 / 绿 / 蓝 / 白 / 青 / 品红 / 橙 | "+mode);
            context.takeScreenshot("rtxpt-705-"+mode+"-colored-window");
            sample(context,"window-colors",Duration.ofSeconds(8));
            backgroundOutput(context);
            frames(context,96);
            context.takeScreenshot("rtxpt-705-"+mode+"-colored-background-2560x1600");
            sample(context,"background-large-colors",Duration.ofSeconds(12));
            context.runOnClient(client -> selection[0]=8);
            frames(context,96);
            var dark=context.takeScreenshot("rtxpt-705-"+mode+"-lights-off");
            for(int color=0;color<3;color++) {
                int index=color;
                context.runOnClient(client -> selection[0]=index);
                frames(context,96);
                var lit=context.takeScreenshot("rtxpt-705-"+mode+"-"+NAMES[color]);
                compareColor(dark,lit,color);
            }
            context.runOnClient(client -> {selection[0]=9;right[0]=false;});
            frames(context,120);
            var left=context.takeScreenshot("rtxpt-705-"+mode+"-shadow-left-light");
            context.runOnClient(client -> right[0]=true);
            frames(context,120);
            var rightImage=context.takeScreenshot("rtxpt-705-"+mode+"-shadow-right-light");
            compareShadow(left,rightImage);
            context.runOnClient(client -> selection[0]=7);
            frames(context,96);
            RenderStatus.demonstration("7.0.5 彩灯、玻璃和猪的实际光追投影 | "+mode+" | 后台输出 2560×1600");
            RealtimeWindow.waitFor(Duration.ofSeconds(15));
            MCVulkanRTClient.LOG.info("MCVULKANRT_SHOWCASE_OK: mode={}, RGB pixel checks, moving white source shadow, background 2560x1600 output and fresh-frame samples completed; actual fullscreen not tested",mode);
        } finally {
            context.runOnClient(client -> {try{registration[0].close();}catch(Exception e){throw new IllegalStateException(e);}});
            RenderStatus.demonstration(null);
            System.clearProperty("mcvulkanrt.blockLightsDisabled");
        }
    }
    private static void backgroundOutput(ClientGameTestContext context) {
        RtxptBackgroundOutput.resize(context,2560,1600);
        frames(context,4,200);
        context.runOnClient(client -> {
            if(RenderStatus.current().mode()!=RenderStatus.Mode.ACTIVE
                    || !TerrainRenderer.runtimeDescription().contains("输出 2560×1600"))
                throw new AssertionError("Background RTXPT output did not follow 2560x1600: "+TerrainRenderer.runtimeDescription());
            MCVulkanRTClient.LOG.info("MCVULKANRT_BACKGROUND_OUTPUT_OK: output=2560x1600, actualFullscreenTest=false, runtime={}",TerrainRenderer.runtimeDescription());
        });
    }
    private static void sample(ClientGameTestContext context,String label,Duration duration) {
        Process sampler=startNativeSampler(context,label,duration);
        context.runOnClient(client -> MCVulkanRTClient.LOG.info("MCVULKANRT_PERF_BEGIN: label={}, pid={}, utc={}, nanoTime={}, delivered={}, costFrame={}, output={}x{}, runtime={}",
                label,ProcessHandle.current().pid(),java.time.Instant.now(),System.nanoTime(),TerrainRenderer.deliveredFrames(),top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.frameNumber(),
                client.gameRenderer.mainRenderTarget().width,client.gameRenderer.mainRenderTarget().height,TerrainRenderer.runtimeDescription()));
        long first=TerrainRenderer.deliveredFrames(),start=System.nanoTime();
        try {
        RealtimeWindow.waitFor(duration);
        long elapsed=System.nanoTime()-start,count=TerrainRenderer.deliveredFrames()-first;
        context.runOnClient(client -> {
            var target=client.gameRenderer.mainRenderTarget();var pacing=client.getFramerateLimitTracker();
            MCVulkanRTClient.LOG.info("MCVULKANRT_PERF_WINDOW: mode={}, label={}, first={}, last={}, freshFrames={}, seconds={}, output={}x{}, internal={}x{}, limit={}, throttle={}, vsync={}, timings={}",
                    System.getProperty("mcvulkanrt.reconstruction","rr"),label,first,TerrainRenderer.deliveredFrames(),count,elapsed/1e9,
                    target.width,target.height,TerrainRenderer.shadowWidth(),TerrainRenderer.shadowHeight(),pacing.getFramerateLimit(),
                    pacing.getThrottleReason(),client.options.enableVsync().get(),FrameTimings.current());
            MCVulkanRTClient.LOG.info("MCVULKANRT_PERF_END: label={}, pid={}, utc={}, nanoTime={}, costFrame={}",label,ProcessHandle.current().pid(),java.time.Instant.now(),System.nanoTime(),top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.frameNumber());
        });
        } finally { stopNativeSampler(context,label,sampler); }
    }
    private static Process startNativeSampler(ClientGameTestContext context,String label,Duration duration) {
        String executable=System.getenv("MCVULKANRT_NATIVE_SAMPLER");
        if(executable==null||executable.isBlank()) return null;
        Path prefix=Path.of(System.getenv("MCVULKANRT_NATIVE_PROFILE")+"-"+label);
        Process[] process={null};
        context.runOnClient(client -> {
            try {
                int osThread=org.lwjgl.system.windows.Kernel32.GetCurrentThreadId();
                process[0]=new ProcessBuilder(executable,Long.toString(ProcessHandle.current().pid()),Integer.toUnsignedString(osThread),
                        Long.toString(duration.plusSeconds(10).toSeconds()),prefix.toString(),System.getenv("MCVULKANRT_NATIVE_SYMBOLS"),"1")
                        .redirectErrorStream(true).redirectOutput(Path.of(prefix+"-sampler.log").toFile()).start();
                MCVulkanRTClient.LOG.info("MCVULKANRT_NATIVE_SAMPLER_START: label={}, pid={}, osThread={}, prefix={}",label,ProcessHandle.current().pid(),osThread,prefix);
            }catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
        });
        context.waitFor(client -> {
            if(!process[0].isAlive()) throw new AssertionError("Native sampler failed before ready; see "+prefix+"-sampler.log");
            return Files.exists(Path.of(prefix+".ready"));
        },200);
        return process[0];
    }
    private static void stopNativeSampler(ClientGameTestContext context,String label,Process sampler) {
        if(sampler==null)return;
        Path prefix=Path.of(System.getenv("MCVULKANRT_NATIVE_PROFILE")+"-"+label);
        try {Files.writeString(Path.of(prefix+".stop"),"stop\n");}
        catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
        context.waitFor(client -> !sampler.isAlive(),400);
        if(sampler.exitValue()!=0) throw new AssertionError("Native sampler incomplete; see "+prefix+"-sampler.log");
        try {MCVulkanRTClient.LOG.info("MCVULKANRT_NATIVE_SAMPLER_OK: label={}, {}",label,Files.readString(Path.of(prefix+"-summary.json")));}
        catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
    }
    private static void compareColor(Path dark,Path lit,int channel) {
        try {
            var a=javax.imageio.ImageIO.read(dark.toFile());var b=javax.imageio.ImageIO.read(lit.toFile());
            long colored=0,bright=0;
            int shift=16-channel*8;
            for(int y=a.getHeight()/3;y<a.getHeight()*9/10;y++)for(int x=a.getWidth()/10;x<a.getWidth()*9/10;x++) {
                int pa=a.getRGB(x,y),pb=b.getRGB(x,y),selected=((pb>>>shift)&255)-((pa>>>shift)&255),other=Integer.MIN_VALUE;
                for(int c=0;c<3;c++) if(c!=channel) other=Math.max(other,((pb>>>(16-c*8))&255)-((pa>>>(16-c*8))&255));
                if(selected>12) bright++;
                if(selected>12 && selected-other>8) colored++;
            }
            if(colored<300) throw new AssertionError("Missing "+NAMES[channel]+" illumination: colored="+colored+", bright="+bright);
            MCVulkanRTClient.LOG.info("MCVULKANRT_RGB_LIGHT_OK: color={}, coloredPixels={}, brightPixels={}",NAMES[channel],colored,bright);
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    private static void compareShadow(Path left,Path right) {
        try {
            var a=javax.imageio.ImageIO.read(left.toFile());var b=javax.imageio.ImageIO.read(right.toFile());
            long darker=0,lighter=0;
            for(int y=a.getHeight()/2;y<a.getHeight()*4/5;y++)for(int x=a.getWidth()/4;x<a.getWidth()*3/4;x++) {
                int pa=a.getRGB(x,y),pb=b.getRGB(x,y),la=0,lb=0;
                for(int c=0;c<3;c++){la+=(pa>>>(c*8))&255;lb+=(pb>>>(c*8))&255;}
                if(lb-la>60) lighter++;if(la-lb>60) darker++;
            }
            if(lighter<300 || darker<300) throw new AssertionError("Side light did not change geometric shadow/lighting: "+lighter+"/"+darker);
            MCVulkanRTClient.LOG.info("MCVULKANRT_SIDE_LIGHT_PIXELS: darker={}, lighter={}; screenshots require geometric shadow inspection",darker,lighter);
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    private static void frames(ClientGameTestContext context,int count) {
        frames(context,count,1800);
    }
    private static void frames(ClientGameTestContext context,int count,int timeoutTicks) {
        long before=TerrainRenderer.deliveredFrames();
        context.waitFor(client -> {
            if(RenderStatus.current().mode()==RenderStatus.Mode.FALLBACK) throw new AssertionError("RT showcase delivery failed");
            return TerrainRenderer.deliveredFrames()>=before+count;
        },timeoutTicks);
    }
}
