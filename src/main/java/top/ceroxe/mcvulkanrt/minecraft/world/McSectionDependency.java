package top.ceroxe.mcvulkanrt.minecraft.world;

/** Independently versioned inputs used by a section compilation lane. */
public enum McSectionDependency {
    SOURCE(1),
    MATERIAL(1 << 1),
    LIGHTING(1 << 2);

    public static final int ALL = SOURCE.bit | MATERIAL.bit | LIGHTING.bit;
    private final int bit;

    McSectionDependency(int bit) {
        this.bit = bit;
    }

    public int bit() {
        return bit;
    }

    public static boolean contains(int mask, McSectionDependency dependency) {
        return (mask & dependency.bit) != 0;
    }

    public static int requireValidMask(int mask) {
        if (mask <= 0 || (mask & ~ALL) != 0) {
            throw new IllegalArgumentException("invalid section dependency mask: " + mask);
        }
        return mask;
    }
}
