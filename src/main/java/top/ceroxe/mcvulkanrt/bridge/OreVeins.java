package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;

/** Selects mineral pixels from the installed colour sprite at atlas build time, not per fragment. */
enum OreVeins {
    NONE, COLOURED, COAL, DEEP_COAL, QUARTZ, NETHER_GOLD;

    static OreVeins forSprite(Identifier id) {
        String path = id.getPath();
        if (!id.getNamespace().equals("minecraft") || !path.startsWith("block/") || !path.endsWith("_ore")) return NONE;
        String name = path.substring(6, path.length() - 4);
        return switch (name.startsWith("deepslate_") ? name.substring(10) : name) {
            case "diamond", "emerald", "lapis", "copper", "iron", "gold", "redstone" -> COLOURED;
            case "coal" -> name.startsWith("deepslate_") ? DEEP_COAL : COAL;
            case "nether_quartz" -> QUARTZ;
            case "nether_gold" -> NETHER_GOLD;
            default -> NONE;
        };
    }

    boolean mineral(int argb) {
        if ((argb >>> 24) < 128) return false;
        int r = argb >> 16 & 255, g = argb >> 8 & 255, b = argb & 255;
        int hi = Math.max(r, Math.max(g,b)), lo = Math.min(r, Math.min(g,b));
        return switch (this) {
            case NONE -> false;
            case COLOURED -> hi - lo >= 18;
            case COAL -> hi < 84;
            case DEEP_COAL -> hi < 46;
            case QUARTZ -> g > 76 && b > 60 && 4 * g > 2 * r;
            case NETHER_GOLD -> r > 145 && g - b > 28;
        };
    }
}
