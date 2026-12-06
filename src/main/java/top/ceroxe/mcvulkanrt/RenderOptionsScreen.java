package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

public final class RenderOptionsScreen extends OptionsSubScreen {
    private static final List<RenderSettings> OPTIMIZATIONS = List.of(
            RenderSettings.CHUNK_BUILD_THREADS, RenderSettings.CHUNK_UPDATE_LATENCY,
            RenderSettings.ENTITY_OCCLUSION, RenderSettings.ENTITY_TRANSLUCENT_SORTING,
            RenderSettings.TERRAIN_TRANSLUCENT_SORTING,
            RenderSettings.FOG_OCCLUSION, RenderSettings.BLOCK_FACE_CULLING,
            RenderSettings.VISIBLE_TEXTURE_ANIMATIONS);
    private static final java.util.EnumSet<RenderSettings> PHOTOGRAPHY = java.util.EnumSet.range(RenderSettings.PHOTO_LENS, RenderSettings.PHOTO_RECORDING);
    private @Nullable Component saveError;

    public RenderOptionsScreen(Screen parent, Options options) {
        super(parent, options, Component.translatable("mcvulkanrt.options.title"));
        layout.setFooterHeight(50);
    }

    @Override
    protected void addOptions() {
        list.addHeader(Component.translatable("mcvulkanrt.options.optimization"));
        OPTIMIZATIONS.forEach(this::addSetting);
        list.addHeader(Component.translatable("mcvulkanrt.options.ray_tracing"));
        for (var setting : RenderSettings.values()) {
            if (!OPTIMIZATIONS.contains(setting) && !PHOTOGRAPHY.contains(setting)) addSetting(setting);
        }
        list.addHeader(Component.translatable("mcvulkanrt.options.camera"));
        PHOTOGRAPHY.forEach(this::addSetting);
    }

    private void addSetting(RenderSettings setting) {
        if (setting == RenderSettings.CHUNK_BUILD_THREADS) {
            var slider = new ThreadLimitSlider();
            slider.setTooltip(Tooltip.create(Component.translatable("mcvulkanrt.tip." + setting.key())));
            list.addSmall(slider, resetButton(setting, slider::restore));
            return;
        }

        var values = setting == RenderSettings.CHUNK_UPDATE_LATENCY
                ? List.of(ChunkUpdateLatency.VANILLA.id(), ChunkUpdateLatency.IMMEDIATE.id(),
                        ChunkUpdateLatency.SOON.id(), ChunkUpdateLatency.DEFERRED.id())
                : IntStream.rangeClosed(setting.min(), setting.max()).boxed().toList();
        var cycle = CycleButton.builder((Integer value) -> valueLabel(setting, value), setting.value())
                .withValues(values)
                .withTooltip(value -> Tooltip.create(Component.translatable("mcvulkanrt.tip." + setting.key())))
                .create(0, 0, 150, 20, settingName(setting), (button, value) -> {
                    if (!save(setting, value)) button.setValue(setting.value());
                });
        list.addSmall(cycle, resetButton(setting, () -> cycle.setValue(setting.value())));
    }

    private Button resetButton(RenderSettings setting, Runnable refresh) {
        return Button.builder(Component.translatable("mcvulkanrt.options.reset"), button -> {
            if (save(setting, null)) refresh.run();
        }).tooltip(Tooltip.create(Component.translatable("mcvulkanrt.options.reset_hint", settingName(setting))))
                .width(60).build();
    }

    private boolean save(RenderSettings setting, @Nullable Integer value) {
        try {
            setting.save(value);
            saveError = null;
            return true;
        } catch (IOException failure) {
            MCVulkanRTClient.LOG.error("Could not save render setting: key={}", setting.key(), failure);
            saveError = Component.translatable("mcvulkanrt.settings.save_failed", settingName(setting));
            return false;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (saveError != null) {
            graphics.centeredText(font, saveError, width / 2, height - 12, 0xFFFF5555);
        }
    }

    private static Component settingName(RenderSettings setting) {
        return Component.translatable("mcvulkanrt.setting." + setting.key());
    }

    private static Component valueLabel(RenderSettings setting, int value) {
        if (setting.isToggle()) return value == 0 ? CommonComponents.OPTION_OFF : CommonComponents.OPTION_ON;
        if (PHOTOGRAPHY.contains(setting)) return switch(setting) {
            case PHOTO_APERTURE -> Component.literal("f/" + top.ceroxe.mcvulkanrt.bridge.CameraExposure.aperture(value));
            case PHOTO_SHUTTER -> Component.literal(value==10 ? "1 s" : "1/" + top.ceroxe.mcvulkanrt.bridge.CameraExposure.shutterDenominator(value) + " s");
            case PHOTO_ISO -> Component.literal("ISO " + top.ceroxe.mcvulkanrt.bridge.CameraExposure.iso(value));
            case PHOTO_COMPENSATION -> Component.literal(top.ceroxe.mcvulkanrt.bridge.CameraExposure.compensation(value) + " EV");
            default -> Component.translatable("mcvulkanrt.camera." + setting.key() + "." + value);
        };
        if (setting == RenderSettings.CHUNK_UPDATE_LATENCY) {
            return Component.translatable("mcvulkanrt.latency." + ChunkUpdateLatency.fromId(value).key());
        }
        if (setting == RenderSettings.CHUNK_BUILD_THREADS && value == 0) {
            return Component.translatable("mcvulkanrt.options.automatic");
        }
        return Component.literal(Integer.toString(value));
    }

    private final class ThreadLimitSlider extends AbstractSliderButton {
        private static final RenderSettings SETTING = RenderSettings.CHUNK_BUILD_THREADS;

        private ThreadLimitSlider() {
            super(0, 0, 150, 20, Component.empty(), (double) SETTING.value() / SETTING.max());
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(CommonComponents.optionNameValue(settingName(SETTING), valueLabel(SETTING, selected())));
        }

        @Override protected void applyValue() {
            // A drag previews the limit. Commit once when the pointer is released.
        }

        @Override public void onRelease(MouseButtonEvent event) {
            super.onRelease(event);
            commit();
        }

        @Override public boolean keyPressed(KeyEvent event) {
            if (canChangeValue && (event.isLeft() || event.isRight())) {
                int next = Math.clamp(selected() + (event.isRight() ? 1 : -1), SETTING.min(), SETTING.max());
                value = (double) next / SETTING.max();
                commit();
                return true;
            }
            return super.keyPressed(event);
        }

        private int selected() { return (int) Math.round(value * SETTING.max()); }

        private void commit() {
            int selected = selected();
            if (selected != SETTING.value()) save(SETTING, selected);
            restore();
        }

        private void restore() {
            value = (double) SETTING.value() / SETTING.max();
            updateMessage();
        }
    }
}
