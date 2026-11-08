package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

final class StatusHud {
    private static boolean visible=!Boolean.getBoolean("mcvulkanrt.hideHud");
    private static long refreshed;
    private static RenderStatus.Mode mode;
    private static String first = "", second = "", third = "", fourth = "", gpu = "";
    private static int contentWidth;
    private static boolean slow;
    private StatusHud() {}
    static void register() {
        var toggle=net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.registerKeyMapping(
            new net.minecraft.client.KeyMapping("key.mcvulkanrt.hud",org.lwjgl.glfw.GLFW.GLFW_KEY_H,net.minecraft.client.KeyMapping.Category.DEBUG));
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client->{while(toggle.consumeClick())visible=!visible;});
        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES, Identifier.fromNamespaceAndPath("mcvulkanrt", "status"), (graphics, delta) -> {
            if(!visible)return;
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
                first = "RT · " + state.detail();
                second = String.format(Locale.ROOT, "FPS %d | RT %.2f ms | 阴影 %d×%d",
                        client.getFps(), state.milliseconds(),
                        top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowWidth(),
                        top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowHeight());
                var timings = FrameTimings.current();
                third = String.format(Locale.ROOT, "P95 %.1f ms | 峰值 %.1f ms | >50ms %d",
                        timings.p95Ms(), timings.maxMs(), timings.over50ms());
                var target = client.gameRenderer.mainRenderTarget();
                fourth = String.format(Locale.ROOT, "%d×%d | 区块 %d | %s", target.width, target.height,
                        client.level.getChunkSource().getLoadedChunksCount(),
                        client.levelRenderer.hasRenderedAllSections() ? "当前渲染队列就绪" : "动态加载中");
                gpu = "显示 GPU " + com.mojang.blaze3d.systems.RenderSystem.getDevice()
                        .getDeviceInfo().name().replace("/PCIe/SSE2", "");
                contentWidth = Math.max(Math.max(client.font.width(first), client.font.width(second)),
                        Math.max(client.font.width(third), client.font.width(fourth))) + 12;
                contentWidth = Math.max(contentWidth, client.font.width(gpu) + 12);
                slow = timings.p95Ms() > 16.67;
                refreshed = now; mode = state.mode();
            }
            int width = contentWidth;
            String demonstration = RenderStatus.demonstration();
            if (demonstration != null) width = Math.max(width, client.font.width(demonstration) + 12);
            graphics.fill(4, 4, width + 4, demonstration == null ? 63 : 74, 0xa010141c);
            graphics.text(client.font, first, 10, 8, color, true);
            graphics.text(client.font, second, 10, 19, 0xffeeeeee, true);
            graphics.text(client.font, third, 10, 30, slow ? 0xffffd078 : 0xffeeeeee, true);
            graphics.text(client.font, fourth, 10, 41, 0xffeeeeee, true);
            graphics.text(client.font, gpu, 10, 52, 0xffeeeeee, true);
            if (demonstration != null) graphics.text(client.font, demonstration, 10, 63, 0xffffff79, true);
        });
    }
}
