package top.ceroxe.mcvulkanrt.ui.visual;

/**
 * Control used to edit a {@link SettingRow}.
 *
 * <ul>
 *   <li>{@code TOGGLE}    - on/off switch, {@code min = 0, max = 1}.</li>
 *   <li>{@code SLIDER}    - integer range {@code min..max} with a value read-out.</li>
 *   <li>{@code STEPPER}   - enumerated values with long labels, stepped with arrows.</li>
 *   <li>{@code SEGMENTED} - at most five short enumerated values, picked with one click.</li>
 * </ul>
 */
public enum RowKind {
    TOGGLE,
    SLIDER,
    STEPPER,
    SEGMENTED
}
