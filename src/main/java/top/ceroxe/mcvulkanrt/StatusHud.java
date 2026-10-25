package top.ceroxe.mcvulkanrt;

import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

final class StatusHud {
    private StatusHud() {}
    static void register() {
        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES, Identifier.fromNamespaceAndPath("mcvulkanrt", "status"), (graphics, delta) -> {
            Minecraft client = Minecraft.getInstance();
            if (client.level == null) return;
            var state = RenderStatus.current();
            int color = switch (state.mode()) {
                case ACTIVE -> 0xff79ed9a;
                case WAITING -> 0xffffd078;
                case DISABLED -> 0xffaaaaaa;
                case FALLBACK -> 0xffff7777;
            };
            String first = "RT · " + state.detail();
            String second = String.format(Locale.ROOT, "FPS %d | RT %.2f ms | 区块 %d",
                    client.getFps(), state.milliseconds(), state.sections());
            int width = Math.max(client.font.width(first), client.font.width(second)) + 12;
            graphics.fill(4, 4, width + 4, 30, 0xa010141c);
            graphics.text(client.font, first, 10, 8, color, true);
            graphics.text(client.font, second, 10, 19, 0xffeeeeee, true);
        });
    }
}
