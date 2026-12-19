package top.ceroxe.mcvulkanrt;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;

/** Evaluate MC's preset (including hardware workarounds) without applying its side effects until commit. */
public final class PresetPreview {
    private static final ThreadLocal<Map<OptionInstance<?>, Object>> ACTIVE = new ThreadLocal<>();
    private PresetPreview() {}

    static Map<OptionInstance<?>, Object> collect(GraphicsPreset preset, Minecraft client) {
        return captureWrites(() -> preset.apply(client));
    }

    /** All watched options have already been staged. Do not re-expand a preset over a manual edit or MC's initial values. */
    static Map<OptionInstance<?>, Object> captureWrites(Runnable action) {
        var result = new IdentityHashMap<OptionInstance<?>, Object>();
        ACTIVE.set(result);
        try { action.run(); }
        finally { ACTIVE.remove(); }
        return result;
    }

    public static boolean capture(OptionInstance<?> option, Object value) {
        var target = ACTIVE.get();
        if (target == null) return false;
        target.put(option, value);
        return true;
    }
}
