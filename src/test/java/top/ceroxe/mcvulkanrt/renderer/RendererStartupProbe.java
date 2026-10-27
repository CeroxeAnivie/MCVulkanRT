package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.rt.renderer.api.*;

/** Native startup probe: no world generation, window, or gameplay changes. */
public final class RendererStartupProbe {
    public static void main(String[] args) throws Exception {
        if(args.length!=0) {
            var directory=java.nio.file.Path.of(args[0]).toAbsolutePath();
            System.setProperty("top.ceroxe.rt.pipelineCache.directory",directory.resolve("pipelines").toString());
            System.setProperty("top.ceroxe.rt.shaderCache.directory",directory.resolve("shaders").toString());
            System.out.println("MC_RT_STARTUP_CACHE_DIRECTORY="+directory);
        }
        long start=System.nanoTime();
        System.out.println("MC_RT_STARTUP_BEGIN");
        try(var renderer=Renderer.open(RendererConfig.builder().sceneShaders(ShadowShaders.program())
                .maxFramesInFlight(2).temporalRendering(TemporalRenderingOptions.disabled()).build())) {
            System.out.printf(java.util.Locale.ROOT,"MC_RT_STARTUP_OPEN_MS=%.3f health=%s%n",(System.nanoTime()-start)/1e6,renderer.health());
            System.out.flush();
        }
        System.out.printf(java.util.Locale.ROOT,"MC_RT_STARTUP_TOTAL_MS=%.3f%n",(System.nanoTime()-start)/1e6);
    }
}
