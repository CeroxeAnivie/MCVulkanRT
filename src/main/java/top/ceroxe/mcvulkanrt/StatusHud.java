package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;

final class StatusHud {
    private static boolean visible=!Boolean.getBoolean("mcvulkanrt.hideHud");
    private static long refreshed;
    private static RenderStatus.Mode mode;
    private static String first = "", hint = "", second = "", fg = "", frameTime = "", output = "", gpu = "";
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
                first = "RT: " + state.detail();
                hint = "按 H 隐藏 HUD";
                var delivery = FrameDeliveryProbe.stats();
                second = String.format(Locale.ROOT, "渲染 %d FPS", client.getFps());
                if (FrameDeliveryProbe.FG_REQUESTED) {
                    if (delivery.presentFps() > 0) {
                        second = String.format(Locale.ROOT, "渲染 %.0f FPS | 呈现 %.0f FPS",
                                delivery.renderFps(), delivery.presentFps());
                    }
                    fg = delivery.presentFps() > 0
                            ? String.format(Locale.ROOT, "DLSS FG: %s | 生成 %.0f FPS", delivery.fg(), delivery.generatedFps())
                            : "DLSS FG: " + delivery.fg();
                }
                var timings = FrameTimings.current();
                frameTime = timings.fps() > 0
                        ? String.format(Locale.ROOT, "渲染帧 P95 %.1f ms | 峰值 %.1f ms | >50 ms %d",
                                timings.p95Ms(), timings.maxMs(), timings.over50ms())
                        : "渲染帧耗时：采样中";
                var target = client.gameRenderer.mainRenderTarget();
                output = String.format(Locale.ROOT, "%d×%d | 视距 %d | RT %.2f ms | 阴影 %d×%d",
                        target.width, target.height, client.options.getEffectiveRenderDistance(), state.milliseconds(),
                        top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowWidth(),
                        top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.shadowHeight());
                gpu = delivery.backend() + " | " + com.mojang.blaze3d.systems.RenderSystem.getDevice()
                        .getDeviceInfo().name().replace("/PCIe/SSE2", "");
                contentWidth = Math.max(Math.max(client.font.width(first), client.font.width(second)),
                        Math.max(client.font.width(fg), client.font.width(frameTime))) + 12;
                contentWidth = Math.max(contentWidth, Math.max(client.font.width(gpu), client.font.width(output)) + 12);
                contentWidth = Math.max(contentWidth, client.font.width(hint) + 12);
                slow = timings.p95Ms() > 16.67;
                refreshed = now; mode = state.mode();
            }
            int width = contentWidth;
            String demonstration = RenderStatus.demonstration();
            if (demonstration != null) width = Math.max(width, client.font.width(demonstration) + 12);
            int presentationOffset = FrameDeliveryProbe.FG_REQUESTED ? 11 : 0;
            graphics.fill(4, 4, width + 4, (demonstration == null ? 74 : 85) + presentationOffset, 0xa010141c);
            graphics.text(client.font, first, 10, 8, color, true);
            graphics.text(client.font, hint, 10, 19, 0xffaaaaaa, true);
            graphics.text(client.font, second, 10, 30, 0xffeeeeee, true);
            if (FrameDeliveryProbe.FG_REQUESTED) graphics.text(client.font, fg, 10, 41, 0xffeeeeee, true);
            graphics.text(client.font, frameTime, 10, 41 + presentationOffset, slow ? 0xffffd078 : 0xffeeeeee, true);
            graphics.text(client.font, output, 10, 52 + presentationOffset, 0xffeeeeee, true);
            graphics.text(client.font, gpu, 10, 63 + presentationOffset, 0xffeeeeee, true);
            if (demonstration != null) graphics.text(client.font, demonstration, 10, 74 + presentationOffset, 0xffffff79, true);
        });
    }
}
