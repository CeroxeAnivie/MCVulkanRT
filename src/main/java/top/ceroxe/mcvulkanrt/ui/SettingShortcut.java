package top.ceroxe.mcvulkanrt.ui;

import java.util.List;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.ui.visual.RowKind;
import top.ceroxe.mcvulkanrt.ui.visual.SettingRow;

/** An extra location in the menu, not another copy of a setting or its draft. */
record SettingShortcut(SettingRow source, String category, String group) implements SettingRow {
    public String id() { return source.id(); }
    public Component label() { return source.label(); }
    public Component description() { return source.description(); }
    public Component impactText() { return source.impactText(); }
    public int impactLevel() { return source.impactLevel(); }
    public Component statusText() { return source.statusText(); }
    public RowKind kind() { return source.kind(); }
    public int value() { return source.value(); }
    public int min() { return source.min(); }
    public int max() { return source.max(); }
    public int defaultValue() { return source.defaultValue(); }
    public Component valueText() { return source.valueText(); }
    public Component defaultText() { return source.defaultText(); }
    public Component rangeText() { return source.rangeText(); }
    public List<Component> options() { return source.options(); }
    public boolean enabled() { return source.enabled(); }
    public Component disabledReason() { return source.disabledReason(); }
    public boolean modified() { return source.modified(); }
    public boolean changed() { return source.changed(); }
    public boolean hero() { return source.hero(); }
    public String parentId() { return source.parentId(); }
    public void set(int value) { source.set(value); }
    public void reset() { source.reset(); }
}
