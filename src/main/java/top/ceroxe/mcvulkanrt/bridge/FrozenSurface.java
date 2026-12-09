package top.ceroxe.mcvulkanrt.bridge;

/** Opaque frozen substrates. The atlas codes are shared with dry_surface.glsl. */
enum FrozenSurface {
    NONE(0, SurfaceRoughness.UNSPECIFIED), SNOW(251,.86f), POWDER(252,.95f), PACKED(253,.38f), BLUE(254,.25f);

    final int layer;
    final float roughness;

    FrozenSurface(int layer, float roughness) { this.layer=layer; this.roughness=roughness; }

    static FrozenSurface forName(String name) {
        return switch (name) {
            case "snow" -> SNOW;
            case "powder_snow" -> POWDER;
            case "packed_ice" -> PACKED;
            case "blue_ice" -> BLUE;
            default -> NONE;
        };
    }
}
