package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;

final class StatusHud {
    private static final long TEXT_REFRESH_NANOS = 250_000_000L;
    private static final long STARTUP_REFRESH_NANOS = 80_000_000L;
    private static final long STARTUP_DOT_INTERVAL_NANOS = 150_000_000L;
    private static final int STARTUP_TEXT_X = 28;
    private static long refreshed;
    private static long startupRefreshed;
    private static double displayedStartupPercent;
    private static RenderStatus.Mode mode;
    private static RenderStatus.Startup shownStartup;
    private static FrameDeliveryProbe.Snapshot shownDelivery;
    private static String first = "", hint = "", second = "", fg = "", frameTime = "", output = "", gpu = "";
    private static String startupLine = "";
    private static int contentWidth;
    private static boolean slow;
    private StatusHud() {}
    private static KeyMapping toggle;

    static Component keyHint(boolean menu) {
        String key = menu ? "mcvulkanrt.tip.statusHud" : "mcvulkanrt.hud.hide";
        return toggle.isUnbound() ? Component.translatable(key + ".unbound")
                : Component.translatable(key, toggle.getTranslatedKeyMessage());
    }

    static void register(KeyMapping.Category category) {
        toggle=net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.mcvulkanrt.hud",org.lwjgl.glfw.GLFW.GLFW_KEY_H,category));
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggle.consumeClick()) {
                if (client.gui.screen() != null || client.gui.overlay() != null || client.level == null) continue;
                try {
                    RenderSettings.STATUS_HUD.save(RenderSettings.STATUS_HUD.enabled() ? 0 : 1);
                } catch (java.io.IOException failure) {
                    MCVulkanRTClient.LOG.error("Could not save HUD visibility", failure);
                    if (client.player != null) client.player.sendOverlayMessage(net.minecraft.network.chat.Component.translatable(
                            "mcvulkanrt.settings.save_failed", net.minecraft.network.chat.Component.translatable("mcvulkanrt.setting.statusHud")));
                }
            }
        });
        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES, Identifier.fromNamespaceAndPath("mcvulkanrt", "status"), (graphics, delta) -> {
            if(!RenderSettings.STATUS_HUD.enabled())return;
            Minecraft client = Minecraft.getInstance();
            if (client.level == null || client.gui.hud.isHidden()) return;
            var state = RenderStatus.current();
            int color = switch (state.mode()) {
                case ACTIVE -> 0xff79ed9a;
                case WAITING -> 0xffffd078;
                case DISABLED -> 0xffaaaaaa;
                case FALLBACK -> 0xffff7777;
            };
            long now = System.nanoTime();
            var startup = state.startup();
            long startupElapsed = startup == null ? 0 : now - startup.startedNanos();
            if (startup != null && (now - startupRefreshed >= STARTUP_REFRESH_NANOS || shownStartup != startup)) {
                double estimate = startup.estimatedPercent(now);
                if (shownStartup == null || shownStartup.startedNanos() != startup.startedNanos()) {
                    displayedStartupPercent = Math.min(estimate, 1);
                } else {
                    double smooth = -Math.expm1(-Math.min(now - startupRefreshed, 250_000_000L) / 250_000_000.0);
                    displayedStartupPercent += Math.max(0, estimate - displayedStartupPercent) * smooth;
                }
                startupLine = String.format(Locale.ROOT, "约 %.1f%% | 已用 %.1f 秒",
                        displayedStartupPercent, startupElapsed / 1e9);
                if (!startup.activePso().isBlank()) startupLine += " | PSO " + startup.activePso();
                if (startup.resolvedComputePipelines() > 0) startupLine += " | 缓存查询 " + startup.resolvedComputePipelines() + " 次";
                int available = graphics.guiWidth() - STARTUP_TEXT_X - 10;
                if (client.font.width(startupLine) > available) {
                    startupLine = client.font.plainSubstrByWidth(startupLine,
                            Math.max(0, available - client.font.width("…"))) + "…";
                }
                startupRefreshed = now;
            }
            var delivery = FrameDeliveryProbe.stats();
            if (now - refreshed >= TEXT_REFRESH_NANOS || mode != state.mode() || shownStartup != startup
                    || shownDelivery != delivery) {
                shownDelivery = delivery;
                first = "RT: " + state.detail();
                hint = keyHint(false).getString();
                second = String.format(Locale.ROOT, "渲染 %d FPS", client.getFps());
                if (FrameDeliveryProbe.requested()) {
                    if (delivery.sampled()) {
                        second = String.format(Locale.ROOT, "渲染 %.0f FPS | 呈现 %.0f FPS",
                                delivery.renderFps(), delivery.presentFps());
                    }
                    fg = "DLSS FG: " + delivery.fg();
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
                refreshed = now; mode = state.mode(); shownStartup = startup;
            }
            int width = contentWidth;
            if (startup != null) width = Math.max(width, client.font.width(startupLine) + STARTUP_TEXT_X + 2);
            String demonstration = RenderStatus.demonstration();
            if (demonstration != null) width = Math.max(width, client.font.width(demonstration) + 12);
            int startupOffset = startup != null ? 11 : 0;
            int presentationOffset = FrameDeliveryProbe.requested() ? 11 : 0;
            int statsOffset = startupOffset + presentationOffset;
            graphics.fill(4, 4, width + 4, (demonstration == null ? 74 : 85) + statsOffset, 0xa010141c);
            graphics.text(client.font, first, 10, 8, color, true);
            if (startup != null) {
                int litDot = (int) (startupElapsed / STARTUP_DOT_INTERVAL_NANOS % 3);
                for (int dot = 0; dot < 3; dot++) {
                    int x = 10 + dot * 5;
                    graphics.fill(x, 22, x + 3, 25, dot == litDot ? color : 0xff78684c);
                }
                graphics.text(client.font, startupLine, STARTUP_TEXT_X, 19, color, true);
            }
            graphics.text(client.font, hint, 10, 19 + startupOffset, 0xffaaaaaa, true);
            graphics.text(client.font, second, 10, 30 + startupOffset, 0xffeeeeee, true);
            if (FrameDeliveryProbe.requested()) graphics.text(client.font, fg, 10, 41 + startupOffset, 0xffeeeeee, true);
            graphics.text(client.font, frameTime, 10, 41 + statsOffset, slow ? 0xffffd078 : 0xffeeeeee, true);
            graphics.text(client.font, output, 10, 52 + statsOffset, 0xffeeeeee, true);
            graphics.text(client.font, gpu, 10, 63 + statsOffset, 0xffeeeeee, true);
            if (demonstration != null) graphics.text(client.font, demonstration, 10, 74 + statsOffset, 0xffffff79, true);
        });
    }
}
