package top.ceroxe.mcvulkanrt;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import net.minecraft.client.OptionInstance;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.internal.ui.pane.core.State;
import top.ceroxe.mcvulkanrt.ui.visual.RowKind;
import top.ceroxe.mcvulkanrt.ui.visual.SettingRow;

/** An edit is local to this menu, never to a recycled row widget or a global store. */
final class GraphicsOption<T> implements SettingRow {
    private final GraphicsSession session;
    private final String category, id;
    private final Component label;
    private final String group;
    private final int min, max;
    private final RowKind kind;
    private final Supplier<T> read, initial;
    private final Consumer<T> write;
    private final Function<Integer, T> decode;
    private final Function<T, Integer> encode;
    private final Function<T, Component> format, tip;
    private final State<Integer> draft;
    private int baseline;
    private boolean clearOverride;
    private List<Component> choices;
    private GraphicsLanguage cached;
    private Component caption;
    final RenderSettings mod;
    final OptionInstance<T> vanilla;

    GraphicsOption(GraphicsSession session, String category, String group, String id, Component label,
                   RowKind kind, int min, int max, Supplier<T> read, Supplier<T> initial, Consumer<T> write,
                   Function<Integer,T> decode, Function<T,Integer> encode, Function<T,Component> format,
                   Function<T,Component> tip, RenderSettings mod, OptionInstance<T> vanilla) {
        this.session = session;
        this.category = category;
        this.group = group;
        this.id = id;
        this.label = label;
        this.kind = kind;
        this.min = min;
        this.max = max;
        this.read = read;
        this.initial = initial;
        this.write = write;
        this.decode = decode;
        this.encode = encode;
        this.format = format;
        this.tip = tip;
        this.mod = mod;
        this.vanilla = vanilla;
        baseline = encode.apply(read.get());
        draft = State.of(baseline);
    }

    public String category() { return category; }
    public String id() { return id; }
    public RowKind kind() { return kind; }
    public int min() { return min; }
    public int max() { return max; }
    public int value() { return draft.get(); }
    public String group() { return group; }
    public Component label() {
        if (cached != session.language) {
            cached = session.language;
            caption = cached.local(label);
            choices = null;
        }
        return caption;
    }
    public int defaultValue() { return encode.apply(initial.get()); }
    public List<Component> options() {
        if (kind == RowKind.SLIDER) return List.of();
        label();
        if (choices == null) choices = IntStream.rangeClosed(min, max).mapToObj(i -> formatted(decode.apply(i))).toList();
        return choices;
    }
    private Component formatted(T selection) {
        String text = session.language.local(format.apply(selection)).getString();
        String prefix = label().getString();
        if (text.startsWith(prefix) && text.length() > prefix.length()) text = text.substring(prefix.length()).replaceFirst("^[\\s:：]+", "");
        return Component.literal(text);
    }
    public Component defaultText() { return formatted(initial.get()); }
    public Component valueText() { return formatted(selected()); }
    public Component rangeText() {
        if (mod == RenderSettings.SHADOW_SCALE) return formatted(decode.apply(max)).copy().append(" – ").append(formatted(decode.apply(min)));
        return formatted(decode.apply(min)).copy().append(" – ").append(formatted(decode.apply(max)));
    }
    public boolean hero() { return mod == RenderSettings.RT; }
    public String parentId() {
        if (mod == null) return id.equals("maxAnisotropyBit") ? "textureFiltering" : null;
        return switch (mod) {
            case ITEM_LIGHTS, PARTICLE_LIGHTS, BEACON_LIGHTS -> "dynamicLights";
            case DYNAMIC_LIGHTS -> "localLights";
            case SUN_PENUMBRA, SHADOW_MOTION -> "shadowReconstruction";
            case SUN_RADIUS -> "sunPenumbra";
            case DIELECTRIC_REFINEMENT -> "dielectricRadiance";
            case LIQUID_SURFACE -> "liquidMedia";
            case ORE_INTENSITY -> "oreGlow";
            case WETNESS -> "rainSurfaceFilm";
            case PIXEL_TRANSMISSION -> "opticalDiffuse";
            case LENS_BLUR, LENS_FALLOFF, LENS_FRINGE, PHOTO_FOCUS -> "photoLens";
            case ADAPTATION, PHOTO_METERING, PHOTO_COMPENSATION, PHOTO_ISO -> "photoExposure";
            default -> null;
        };
    }
    public boolean modified() { return value() != defaultValue(); }
    public boolean changed() { return value() != baseline || clearOverride; }
    public Component disabledReason() { return session.language.local(session.disabledReason(this)); }
    public boolean enabled() { return session.disabledReason(this) == null; }
    public Component description() {
        var info = tip.apply(selected()).copy();
        return session.language.local(info);
    }
    public int impactLevel() { return GraphicsFeedback.impact(id, value()).level; }
    public Component impactText() {
        return session.language.local(GraphicsFeedback.impact(id, value()).text());
    }
    public Component statusText() { return session.language.local(session.status(this)); }
    record Draft(int index, boolean reset) {}
    Draft snapshot() { return new Draft(value(), clearOverride); }
    void stage(Draft state) { draft.set(state.index()); clearOverride = state.reset(); }
    @SuppressWarnings("unchecked") int indexOf(Object value) { return encode.apply((T)value); }
    Runnable restorePoint() {
        T previous = read.get();
        return () -> write.accept(previous);
    }

    public void set(int index) {
        if (!enabled() || index < min || index > max || index == value()) return;
        clearOverride = false;
        draft.set(index);
        session.edited(this);
    }

    public void reset() {
        stageDefault();
        session.edited(this);
    }

    void stageDefault() {
        clearOverride = mod != null && mod.override() != null;
        draft.set(defaultValue());
    }

    void reload() {
        baseline = encode.apply(read.get());
        clearOverride = false;
        draft.set(baseline);
    }

    T selected() { return decode.apply(value()); }
    Integer override() { return clearOverride ? null : value(); }
    void publish() { write.accept(selected()); }
    boolean valid() { return vanilla == null || vanilla.values().validateValue(selected()).filter(selected()::equals).isPresent(); }

    /** Options.save logs errors instead of returning them. Verify just the video values we published. */
    void verifySaved(java.util.Map<String,String> fields) throws java.io.IOException {
        String key = switch (id) {
            case "ambientOcclusion" -> "ao";
            case "cloudStatus" -> "renderClouds";
            case "framerateLimit" -> "maxFps";
            case "panoramaSpeed" -> "panoramaScrollSpeed";
            case "hideLightningFlash" -> "hideLightningFlashes";
            default -> id;
        };
        if (vanilla == null) {
            String actual = net.minecraft.client.Minecraft.getInstance().getWindow().getPreferredFullscreenVideoMode()
                    .map(com.mojang.blaze3d.platform.VideoMode::write).orElse(null);
            if (!java.util.Objects.equals(actual, fields.get(key))) throw new java.io.IOException("Video mode not saved");
            return;
        }
        var encoded = vanilla.codec().encodeStart(com.mojang.serialization.JsonOps.INSTANCE, vanilla.get()).getOrThrow();
        if (!fields.containsKey(key) || !encoded.equals(com.google.gson.JsonParser.parseString(fields.get(key))))
            throw new java.io.IOException("Minecraft failed to save video setting: " + key);
    }

    @SuppressWarnings("unchecked")
    void stageVanilla(Object value) { draft.set(encode.apply((T)value)); }
}
