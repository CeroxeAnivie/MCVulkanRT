package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

final class StatusHud {
    private static boolean visible = true;
    private static final boolean DETAILED = Boolean.parseBoolean(System.getProperty("mcvulkanrt.debugHud", "true"));
    private static long refreshed;
    private static RenderStatus.Mode mode;
    private static String first = "", second = "", third = "", fourth = "", gpu = "", pacing = "";
    private static int contentWidth;
    private static boolean slow;
    private StatusHud() {}
    static void register() {
        var toggle = net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.registerKeyMapping(
                new net.minecraft.client.KeyMapping("key.mcvulkanrt.hud", org.lwjgl.glfw.GLFW.GLFW_KEY_H,
                        net.minecraft.client.KeyMapping.Category.DEBUG));
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggle.consumeClick()) visible = !visible;
        });
        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES, Identifier.fromNamespaceAndPath("mcvulkanrt", "status"), (graphics, delta) -> {
            if (!visible) return;
            Minecraft client = Minecraft.getInstance();
            if (client.level == null) return;
            var state = RenderStatus.current();
            int color = switch (state.mode()) {
                case ACTIVE -> 0xff79ed9a;
                case WAITING -> 0xffffd078;
                case DISABLED -> 0xffaaaaaa;
                case FALLBACK -> 0xffff7777;
            };
            long now = System.nanoTime();
            if (now - refreshed >= 250_000_000L || mode != state.mode()) {
                if (DETAILED) refreshDetailed(client,state,now);
                else refreshCompact(client,state,now);
            }
            String demonstration = DETAILED ? RenderStatus.demonstration() : null;
            int width = contentWidth;
            if (DETAILED) width = Math.max(width, client.font.width(top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.runtimeDescription()) + 12);
            if (demonstration != null) width = Math.max(width, client.font.width(demonstration) + 12);
            var ranking = DETAILED ? top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.ranking() : new String[0];
            for (var line : ranking) width = Math.max(width, client.font.width(line) + 32);
            graphics.fill(4, 4, width + 4, DETAILED ? 85 + ranking.length * 11 + (demonstration == null ? 0 : 11) : 32, 0xa010141c);
            graphics.text(client.font, first, 10, 8, color, true);
            if (!DETAILED) {
                graphics.text(client.font, second, 10, 19, 0xffeeeeee, true);
                return;
            }
            graphics.text(client.font, second, 10, 19, 0xffeeeeee, true);
            graphics.text(client.font, third, 10, 30, slow ? 0xffffd078 : 0xffeeeeee, true);
            graphics.text(client.font, fourth, 10, 41, 0xffeeeeee, true);
            graphics.text(client.font, gpu, 10, 52, 0xffeeeeee, true);
            graphics.text(client.font, pacing, 10, 63, 0xffeeeeee, true);
            graphics.text(client.font, top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.runtimeDescription(), 10, 74, 0xffaaaaee, true);
            for (int i=0;i<ranking.length;i++) graphics.text(client.font, (i+1)+". "+ranking[i], 10, 85+i*11, 0xffeeeeee, true);
            if (demonstration != null) graphics.text(client.font, demonstration, 10, 85+ranking.length*11, 0xffffff79, true);
        });
    }

    private static void refreshCompact(Minecraft client,RenderStatus.Snapshot state,long now) {
        first = String.format(Locale.ROOT, "FPS %d | RT %s", client.getFps(), switch (state.mode()) {
            case ACTIVE -> "已接管";
            case WAITING -> "等待世界";
            case DISABLED -> "未启用";
            case FALLBACK -> "故障回退";
        });
        String displayGpu = displayGpuName();
        String rtGpu = state.mode() == RenderStatus.Mode.ACTIVE
                ? top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.activeGpuName() : null;
        second = rtGpu == null ? "显示 GPU " + displayGpu : "RT GPU " + rtGpu + " | 显示 " + displayGpu;
        contentWidth = Math.max(client.font.width(first), client.font.width(second)) + 12;
        refreshed = now; mode = state.mode();
    }

    private static String displayGpuName() {
        return com.mojang.blaze3d.systems.RenderSystem.getDevice()
                .getDeviceInfo().name().replace("/PCIe/SSE2", "");
    }

    private static void refreshDetailed(Minecraft client,RenderStatus.Snapshot state,long now) {
        boolean diagnostics = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.enabled();
        first = "RT · " + state.detail() + " | 诊断 " + (diagnostics
                ? (top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.deep() ? "深度" : "摘要") : "关闭");
        double rtGpuMs = top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.gpuMilliseconds();
        second = diagnostics ? String.format(Locale.ROOT, "FPS %d | RT链 %.2f ms | %s",
                client.getFps(), state.milliseconds(), Double.isFinite(rtGpuMs)
                        ? String.format(Locale.ROOT, "RT GPU累计均值 %.2f ms", rtGpuMs) : "RT GPU 未测量")
                : String.format(Locale.ROOT, "FPS %d | RT链 %.2f ms",client.getFps(),state.milliseconds());
        var timings = FrameTimings.current();
        third = diagnostics ? String.format(Locale.ROOT, "P95 %.1f ms | 峰值 %.1f ms | >50ms %d",
                timings.p95Ms(), timings.maxMs(), timings.over50ms()) : "诊断已停止 | F8 总开关 | F9 采集级别";
        var target = client.gameRenderer.mainRenderTarget();
        fourth = String.format(Locale.ROOT, "%d×%d | 区块 %d | %s", target.width, target.height,
                client.level.getChunkSource().getLoadedChunksCount(),
                client.levelRenderer.hasRenderedAllSections() ? "当前渲染队列就绪" : "动态加载中");
        gpu = "显示 GPU " + displayGpuName();
        var limiter=client.getFramerateLimitTracker();
        int limit=limiter.getFramerateLimit();
        pacing="帧率上限 "+(limit>=net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF?"∞":Integer.toString(limit))
                +" | VSync "+(client.options.enableVsync().get()?"开":"关")+" | 节流 "+limiter.getThrottleReason();
        contentWidth = Math.max(Math.max(client.font.width(first), client.font.width(second)),
                Math.max(client.font.width(third), client.font.width(fourth))) + 12;
        contentWidth = Math.max(contentWidth, client.font.width(gpu) + 12);
        contentWidth = Math.max(contentWidth, client.font.width(pacing) + 12);
        slow = timings.p95Ms() > 16.67;
        refreshed = now; mode = state.mode();
    }
}
