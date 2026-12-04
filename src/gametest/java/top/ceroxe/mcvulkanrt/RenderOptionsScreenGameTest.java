package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Properties;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class RenderOptionsScreenGameTest {
    static void run(ClientGameTestContext context) {
        var entityOcclusion = RenderSettings.ENTITY_OCCLUSION;
        var buildThreads = RenderSettings.CHUNK_BUILD_THREADS;
        var video = context.computeOnClient(client -> {
            var screen = new VideoSettingsScreen(client.gui.screen(), client, client.options);
            client.gui.setScreen(screen);
            return screen;
        });
        openSettings(context, video);
        context.runOnClient(client -> {
            var screen = (RenderOptionsScreen) client.gui.screen();
            var slider = required(screen, widget -> widget instanceof AbstractSliderButton);
            click(screen, slider, slider.getWidth() - 3);
            var toggle = entityToggle(screen);
            click(screen, toggle, toggle.getWidth() / 2);
            if (buildThreads.value() != 64 || !entityOcclusion.enabled()) {
                throw new AssertionError("Slider or toggle did not update the active setting");
            }
            expectSaved(buildThreads, "64");
            expectSaved(entityOcclusion, "1");
            screen.onClose();
            if (client.gui.screen() != video) throw new AssertionError("Done did not return to video settings");
        });

        openSettings(context, video);
        context.runOnClient(client -> {
            var screen = (RenderOptionsScreen) client.gui.screen();
            var toggle = entityToggle(screen);
            if (!Integer.valueOf(1).equals(toggle.getValue())) {
                throw new AssertionError("Reopening the screen lost the saved value");
            }
            var reset = required(screen, widget -> widget instanceof Button
                    && widget.getY() == toggle.getY()
                    && widget.getMessage().equals(Component.translatable("mcvulkanrt.options.reset")));
            click(screen, reset, reset.getWidth() / 2);
            if (entityOcclusion.enabled() || !Integer.valueOf(0).equals(toggle.getValue())) {
                throw new AssertionError("Reset did not restore the active value and control");
            }
            expectSaved(entityOcclusion, null);
            var done = required(screen, widget -> widget instanceof Button && widget.getMessage().equals(CommonComponents.GUI_DONE));
            click(screen, done, done.getWidth() / 2);
            if (client.gui.screen() != video) throw new AssertionError("Done did not return to video settings");
            video.onClose();
        });
        MCVulkanRTClient.LOG.info("RENDER_OPTIONS_SCREEN_SMOKE_PASS");
    }

    private static void openSettings(ClientGameTestContext context, VideoSettingsScreen video) {
        context.waitTicks(2);
        context.runOnClient(client -> {
            var entry = required(video, widget -> widget instanceof Button
                    && widget.getMessage().equals(Component.translatable("mcvulkanrt.options.title")));
            click(video, entry, entry.getWidth() / 2);
            if (!(client.gui.screen() instanceof RenderOptionsScreen)) {
                throw new AssertionError("MCVulkanRT button did not open its settings screen");
            }
        });
        context.waitTicks(2);
    }

    private static CycleButton<?> entityToggle(Screen screen) {
        var name = Component.translatable("mcvulkanrt.setting.entityOcclusion").getString();
        return (CycleButton<?>) required(screen, widget -> widget instanceof CycleButton<?> && widget.getMessage().getString().contains(name));
    }

    private static void expectSaved(RenderSettings setting, String value) {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(FabricLoader.getInstance().getConfigDir().resolve("mcvulkanrt-render.properties"))) {
            properties.load(reader);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        if (!java.util.Objects.equals(value, properties.getProperty(setting.key()))) {
            throw new AssertionError("Unexpected saved override for " + setting.key());
        }
    }

    private static void click(Screen screen, AbstractWidget widget, int offset) {
        var event = new MouseButtonEvent(widget.getX() + offset, widget.getY() + widget.getHeight() / 2.0, new MouseButtonInfo(0, 0));
        if (!screen.mouseClicked(event, false)) throw new AssertionError("Click missed " + widget.getMessage().getString());
        screen.mouseReleased(event);
    }

    private static AbstractWidget required(Screen screen, Predicate<AbstractWidget> filter) {
        var widget = find(screen, filter);
        if (widget == null) throw new AssertionError("Control missing in " + screen.getTitle().getString());
        return widget;
    }

    private static AbstractWidget find(GuiEventListener listener, Predicate<AbstractWidget> filter) {
        if (listener instanceof AbstractWidget widget && filter.test(widget)) return widget;
        if (listener instanceof ContainerEventHandler container) {
            for (var child : container.children()) {
                var widget = find(child, filter);
                if (widget != null) return widget;
            }
        }
        return null;
    }
}
