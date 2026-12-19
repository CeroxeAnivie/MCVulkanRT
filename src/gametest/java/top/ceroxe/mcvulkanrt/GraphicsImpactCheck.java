package top.ceroxe.mcvulkanrt;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import static top.ceroxe.mcvulkanrt.RenderSettings.*;

/** Paired fixed-camera frame intervals. No native profiler or product benchmark hook is installed. */
final class GraphicsImpactCheck {
    private record Case(String name, Map<RenderSettings,Integer> changes) {}
    static void run(ClientGameTestContext context) {
        var base = new Case("base", Map.of());
        var tests = List.of(new Case("rtOff", Map.of(RT,0)), new Case("full", Map.of(SHADOW_SCALE,1)),
                new Case("half", Map.of(SHADOW_SCALE,2)), new Case("fifth", Map.of(SHADOW_SCALE,5)),
                new Case("color", Map.of(PHOTO_COLOR,0)), new Case("bloom", Map.of(BLOOM,0)));
        int rounds = Integer.getInteger("mcvulkanrt.impactRounds", 3);
        context.runOnClient(mc -> MCVulkanRTClient.LOG.info("IMPACT_START gpu={} extent={}x{} chunks={} vsync={} fg={}",
                com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().name(),mc.getWindow().getWidth(),mc.getWindow().getHeight(),
                mc.options.getEffectiveRenderDistance(),mc.options.enableVsync().get(),FRAME_GENERATION.enabled()));
        try {
            for (int i=0; i<rounds; i++) {
                for (var test : (i%2 == 0 ? tests : tests.reversed())) {
                    measure(context,base);
                    measure(context,test);
                    if (rounds == 1) break;
                }
                measure(context,base);
            }
        } finally { context.runOnClient(mc -> RenderSettings.preview(Map.of())); }
    }

    private static void measure(ClientGameTestContext context, Case test) {
        context.runOnClient(mc -> RenderSettings.preview(test.changes));
        context.waitTicks(18);
        context.runOnClient(mc -> FrameTimings.reset());
        long initial = TerrainRenderer.deliveredFrames();
        context.waitTicks(60);
        context.runOnClient(mc -> {
            var timings = FrameTimings.current();
            long frames = TerrainRenderer.deliveredFrames() - initial;
            if (timings.fps() <= 0 || (RT.enabled() ? frames <= 0 : frames != 0)) throw new AssertionError("No valid frame window " + test.name);
            try {
                var field = FrameTimings.class.getDeclaredField("intervals");
                var size = FrameTimings.class.getDeclaredField("size");
                field.setAccessible(true); size.setAccessible(true);
                var samples = Arrays.copyOf((long[])field.get(null), size.getInt(null));
                if (samples.length < 20) throw new AssertionError("Insufficient measured frames");
                Arrays.sort(samples);
                MCVulkanRTClient.LOG.info("IMPACT case={} samples={} rtFrames={} grid={} p50us={} p95us={}", test.name,
                        samples.length,frames,TerrainRenderer.shadowWidth(),samples[samples.length/2]/1000,samples[(samples.length*95-1)/100]/1000);
            } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
        });
    }
}
