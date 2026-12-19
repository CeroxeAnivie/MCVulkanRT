package top.ceroxe.mcvulkanrt;

import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.ui.visual.RowKind;
import top.ceroxe.mcvulkanrt.ui.visual.SettingRow;
import static top.ceroxe.mcvulkanrt.RenderSettings.*;

/** A shortcut to several drafts, never a second owner of their saved values. */
final class QualityProfile implements SettingRow {
    private static final int BALANCED = 2;
    private record Recipe(int distance, int scale, int dynamic, int entities, int reflections, int refinement, int fill) {}
    private static final List<Recipe> RECIPES = List.of(
            new Recipe(8,  5, 0, 0, 0, 0, 0),
            new Recipe(12, 4, 1, 1, 1, 1, 1),
            new Recipe(16, 2, 1, 1, 1, 1, 1),
            new Recipe(20, 1, 1, 1, 1, 1, 1));
    private static final List<RenderSettings> KEYS = List.of(SHADOW_SCALE, DYNAMIC_LIGHTS, ENTITY_GEOMETRY,
            DIELECTRIC_RADIANCE, DIELECTRIC_REFINEMENT, LOCAL_DIFFUSE_FILL, LOCAL_LIGHTS, SHADOW_RECONSTRUCTION, CINEMATIC_ATMOSPHERE);
    private final GraphicsSession session;
    private final List<GraphicsOption<?>> targets;
    private List<GraphicsOption.Draft> custom;
    private int current;

    QualityProfile(GraphicsSession session) {
        this.session = session;
        targets = new java.util.ArrayList<>();
        for (var key : KEYS) targets.add(session.require(key.key()));
        targets.add(session.require("renderDistance"));
        refresh();
    }

    private List<Integer> values(Recipe r) {
        return List.of(r.scale, r.dynamic, r.entities, r.reflections, r.refinement, r.fill, 1, 1, 1,
                session.require("renderDistance").indexOf(r.distance));
    }

    void refresh() {
        current = 0;
        var actual = targets.stream().map(GraphicsOption::value).toList();
        for (int i = 0; i < RECIPES.size(); i++) if (actual.equals(values(RECIPES.get(i)))) current = i + 1;
        if (current == 0) custom = targets.stream().map(GraphicsOption::snapshot).toList();
    }

    void clear() { custom = null; refresh(); }
    @Override public void set(int value) {
        if (value < 0 || value > max() || value == current) return;
        if (value == 0) {
            if (custom == null) { reset(); return; }
            for (int i = 0; i < targets.size(); i++) targets.get(i).stage(custom.get(i));
        } else {
            var next = values(RECIPES.get(value - 1));
            for (int i = 0; i < targets.size(); i++) targets.get(i).stage(new GraphicsOption.Draft(next.get(i), false));
        }
        session.edited(session.require("renderDistance"));
    }
    @Override public void reset() {
        targets.forEach(GraphicsOption::stageDefault);
        session.edited(session.require("renderDistance"));
    }
    private Component text(String key) { return session.language.local(Component.translatable("mcvulkanrt.profile." + key)); }
    public String category() { return "general"; }
    public String group() { return "essentials"; }
    public String id() { return "qualityProfile"; }
    public RowKind kind() { return RowKind.STEPPER; }
    public Component label() { return text("title"); }
    public Component description() { return text("tip" + current); }
    public Component valueText() { return text("" + current); }
    public Component defaultText() { return text(Integer.toString(defaultValue())); }
    public Component rangeText() { return text("range"); }
    public Component statusText() { return text("staged"); }
    public int impactLevel() { return GraphicsFeedback.impact(id(), current).level; }
    public Component impactText() { return session.language.local(GraphicsFeedback.impact(id(), current).text()); }
    public List<Component> options() { return IntStream.rangeClosed(min(), max()).mapToObj(i -> text("" + i)).toList(); }
    public int min() { return 0; }
    public int max() { return RECIPES.size(); }
    public int value() { return current; }
    public int defaultValue() { return BALANCED; }
    public boolean enabled() { return true; }
    public Component disabledReason() { return null; }
    public boolean modified() { return targets.stream().anyMatch(GraphicsOption::modified); }
    public boolean changed() { return false; } // Count the affected settings only.
}
