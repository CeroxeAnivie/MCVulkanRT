package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;

/** Optical defaults for terrain materials whose Minecraft render layer is translucent. */
public final class TerrainOptics {
    public static final float DEFAULT_IOR = 1.5f;
    public static final float ICE_IOR = 1.31f;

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

    static boolean isClearGlass(Identifier sprite) {
        return sprite!=null&&sprite.getNamespace().equals("minecraft")
                &&(sprite.getPath().equals("block/glass")||sprite.getPath().equals("block/glass_pane_top"));
    }

    static boolean isGlassSprite(Identifier sprite){
        if(sprite==null || !sprite.getNamespace().equals("minecraft"))return false;
        String path=sprite.getPath();
        String name=path.substring(path.lastIndexOf('/')+1);
        return name.equals("glass")||name.equals("glass_pane_top")||name.endsWith("_stained_glass")
                ||name.endsWith("_stained_glass_pane_top");
    }

    static boolean blocksLight(Identifier sprite) {
        return isOpaqueFluidSprite(sprite)||sprite!=null&&sprite.getNamespace().equals("minecraft")
                &&sprite.getPath().equals("block/tinted_glass");
    }


}
