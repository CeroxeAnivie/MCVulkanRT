package top.ceroxe.mcvulkanrt.bridge;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;

/** Optical defaults for terrain materials whose Minecraft render layer is translucent. */
public final class TerrainOptics {
    public static final float DEFAULT_IOR = 1.5f;
    public static final float ICE_IOR = 1.31f;
    private static final Set<String> STAINED_GLASS_SPRITES = stainedGlassSprites();
    private static final byte[] STAINED_INTERFACE = stainedInterface(1);
    private static final byte[] PANE_INTERFACE = stainedInterface(2./16.);

    private static byte[] stainedInterface(double thickness) {
        byte[] table = new byte[256];
        for (int i = 0; i < table.length; i++) {
            // Each block crossing encounters two faces. Apply half its optical density at each;
            // Fresnel reflection is evaluated independently by the ray/face intersection.
            double face = Math.pow(stainedUnitTransmission(i), thickness / 2);
            table[i] = (byte)Math.round(255 * (1.055 * Math.pow(face, 1 / 2.4) - .055));
        }
        return table;
    }

    static double stainedUnitTransmission(int color) {
        float srgb = color / 255f;
        double linear = srgb <= .04045f ? srgb / 12.92f : Math.pow((srgb + .055f) / 1.055f, 2.4);
        // Scale optical density, not outgoing radiance. A dyed block should
        // transmit detail through several crossings without emitting light.
        // Volume, shadow faces and the local light field share this calibration.
        return Math.pow(.07 + .86 * linear, 2. / 3.);
    }

    static byte[] stainedFacePixels(byte[] rgba, boolean pane) {
        byte[] table = pane ? PANE_INTERFACE : STAINED_INTERFACE;
        byte[] result = new byte[rgba.length];
        for (int i = 0; i < rgba.length; i += 4) {
            for (int c = 0; c < 3; c++) result[i+c] = table[rgba[i+c] & 255];
            result[i+3] = (byte)255;
        }
        return result;
    }

    /** Near-neutral dielectric transmission; vanilla glass RGB belongs to its diffuse layer. */
    static byte[] clearGlassTransmissionPixels(byte[] rgba) {
        byte[] result = rgba.clone();
        for (int i = 0; i < result.length; i += 4) {
            result[i] = result[i + 1] = result[i + 2] = (byte)252;
        }
        return result;
    }

    private TerrainOptics() {}

    public static float indexOfRefraction(Identifier sprite) {
        if (sprite == null) return DEFAULT_IOR;
        String path = sprite.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        return isIceSprite(name) ? ICE_IOR : DEFAULT_IOR;
    }

    private static boolean isIceSprite(String name){
        return name.equals("ice")||name.equals("packed_ice")||name.equals("blue_ice")
                ||name.endsWith("_ice")||name.startsWith("frosted_ice_");
    }

    public static boolean isOpaqueFluidSprite(Identifier sprite) {
        if(sprite==null || !sprite.getNamespace().equals("minecraft"))return false;
        String path=sprite.getPath();
        return path.equals("lava_still")||path.equals("lava_flow")
                ||path.endsWith("/lava_still")||path.endsWith("/lava_flow");
    }

    static boolean isGlassSprite(Identifier sprite){
        if(sprite==null || !sprite.getNamespace().equals("minecraft"))return false;
        String path=sprite.getPath();
        String name=path.substring(path.lastIndexOf('/')+1);
        return name.equals("glass")||name.equals("glass_pane_top")||name.endsWith("_stained_glass")
                ||name.endsWith("_stained_glass_pane_top");
    }

    static boolean isStainedGlassSprite(Identifier sprite) {
        return sprite != null && sprite.getNamespace().equals("minecraft") && STAINED_GLASS_SPRITES.contains(sprite.getPath());
    }

    private static Set<String> stainedGlassSprites() {
        var paths = new HashSet<String>();
        for (var dye : DyeColor.values()) {
            String face = "block/" + dye.getName() + "_stained_glass";
            paths.add(face);
            paths.add(face + "_pane_top");
        }
        return Set.copyOf(paths);
    }
}
