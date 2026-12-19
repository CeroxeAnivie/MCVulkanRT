package top.ceroxe.mcvulkanrt.ui.visual;

import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Visual contract of one settings row. The view never touches the persistence layer: it only reads
 * the state below and reports user input through {@link #set(int)} and {@link #reset()}.
 *
 * <p>Index convention: every kind uses {@code index = value() - min()}, so {@link #options()} has
 * {@code max() - min() + 1} entries and a {@code TOGGLE} is simply {@code min = 0, max = 1}.
 * Row order in the list passed to the view is the display order; rows sharing a {@link #group()}
 * and listed next to each other form one section.
 */
public interface SettingRow {
    /** Stable key: a {@code RenderSettings.key} or a vanilla option id. */
    String id();

    /** Page id: general, quality, raytracing, materials, camera, performance or advanced. */
    String category();

    /** Section id inside the page, e.g. lighting, shadows, qualityGroup, texture. */
    String group();

    Component label();

    /** Body text of the info card; may be {@code null}. */
    Component description();

    RowKind kind();

    /** Current value, including changes that are staged but not applied yet. */
    int value();

    int min();

    int max();

    int defaultValue();

    /** Text of the current value; also used for toggles (on/off). */
    Component valueText();

    /** Text of the default value. */
    Component defaultText();

    /**
     * Human-readable range for the info card, e.g. {@code 关 – 开} or {@code 2 – 32}. The default
     * derives it from the stored indices; override it when the index is not what the player sees
     * (for example a slider whose index 0 means "off").
     */
    default Component rangeText() {
        if (kind() == RowKind.SLIDER) return Component.literal(min() + " – " + max());
        var options = options();
        if (options.isEmpty()) return Component.empty();
        return Component.empty().append(options.getFirst()).append(" – ").append(options.getLast());
    }

    /** Texts for {@code value - min} in {@code 0 .. max - min}; used by STEPPER and SEGMENTED. */
    List<Component> options();

    /** {@code false} dims the row and shows a lock; {@link #disabledReason()} explains why. */
    boolean enabled();

    Component disabledReason();

    /**
     * Short performance note for the info card, e.g. {@code 高 · GPU}, {@code 随场景 · CPU} or
     * {@code Low · GPU}; {@code null} when the row has none. Keep it within about 16 CJK characters
     * or 26 Latin characters: it is shown as a pill and must not need cutting.
     */
    default Component impactText() {
        return null;
    }

    /**
     * Performance impact of this option or preset: {@code 3} large (red), {@code 2} medium (yellow),
     * {@code 1} small (green). Rows without one return {@code 0}; there is no fourth level. It only
     * colours the performance impact text ({@link #impactText()}) in the info card and the floating
     * tip; option rows carry no mark.
     */
    default int impactLevel() {
        return 0;
    }

    /**
     * Short run-time state for the info card, e.g. {@code 运行中}, {@code 等待进入世界},
     * {@code 应用后生效} or {@code 重启后生效}; {@code null} when the row has none. Same length
     * budget as {@link #impactText()}.
     */
    default Component statusText() {
        return null;
    }

    /** {@code true} when the saved value differs from the default (amber dot, reset button). */
    boolean modified();

    /** {@code true} when a staged value is waiting for apply/undo. */
    boolean changed();

    /** The master switch of the ray tracing page is drawn as a wide hero row. */
    default boolean hero() {
        return "rt".equals(id());
    }

    /** Id of the row this one depends on, drawn as a tree branch; {@code null} when independent. */
    default String parentId() {
        return null;
    }

    /** Stages a new value. Staged values do not take effect until the host applies them. */
    void set(int value);

    /** Restores this row to its default and clears its saved override. */
    void reset();
}
