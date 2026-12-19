package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import top.ceroxe.mcvulkanrt.RenderSettings;

/** World-camera projection and the corresponding image-space response. Settings IDs are in declaration order. */
public enum PhotoOpticsLens {
    // Projection width, equidistant mapping, defocus scale, peripheral squeeze, falloff (stops), lateral color (px at 1080p).
    OFF       (1,    false, 0,    0,    0,    0),
    WIDE      (1.55f,false, 0,    0,    .44f, .85f),
    FISHEYE   (3.5f, true,  0,    0,    .88f, 1.5f),
    PORTRAIT  (1,    false, .14f, 0,    .25f, 0),
    SWIRL     (1,    false, .18f, .82f, .68f, 0),
    DIFFUSION (1,    false, 0,    0,    .18f, 0),
    ANAMORPHIC(1,    false, .16f, 0,    .20f, 0),
    SOFT_PUPIL(1,    false, .14f, 0,    .06f, 0);

    static final int FRAME_BYTES = 7 * 4 * Float.BYTES;
    private static final PhotoOpticsLens[] LENSES = values();
    // Inverse axial distance (blocks^-1): -1 = sample center depth; 0 = infinity.
    private static final float[] FOCUS = {-1, 1 / .75f, 1 / 1.5f, 1 / 3f, 1 / 6f, 1 / 12f, 1 / 32f, 0};
    private final float projectionWidth, blur, squeeze, edgeStops, colorOffset;
    private final boolean equidistant;

    PhotoOpticsLens(float projectionWidth, boolean equidistant, float blur, float squeeze, float edgeStops, float colorOffset) {
        this.projectionWidth = projectionWidth;
        this.equidistant = equidistant;
        this.blur = blur;
        this.squeeze = squeeze;
        this.edgeStops = edgeStops;
        this.colorOffset = colorOffset;
    }

    static PhotoOpticsLens selected() {
        return RenderSettings.CINEMATIC_ATMOSPHERE.enabled() && RenderSettings.RT.enabled()
                ? LENSES[RenderSettings.PHOTO_LENS.value()] : OFF;
    }

    /** Vertical perspective FOV in degrees, before both the world frustum and draw projection are built. */
    public float worldFov(float vanilla) {
        if (projectionWidth == 1 || !(vanilla > 0 && vanilla < 150)) return vanilla;
        double halfHeight = Math.tan(Math.toRadians(vanilla) * .5) * projectionWidth;
        return (float) Math.min(150, Math.toDegrees(2 * Math.atan(halfHeight)));
    }

    ByteBuffer writeFrame(ByteBuffer dst, float tanHalfX, float tanHalfY, float near, float far,
                          int focus, float fallbackFStop, boolean metered, boolean reflections) {
        dst.clear();
        dst.putFloat(tanHalfX).putFloat(tanHalfY).putFloat(1 / near - 1 / far).putFloat(1 / far);
        dst.putFloat(FOCUS[focus]).putFloat(fallbackFStop).putFloat(metered ? 1 : 0).putFloat(blur * RenderSettings.LENS_BLUR.factor());
        dst.putFloat(equidistant ? 1 : 0).putFloat(squeeze).putFloat(edgeStops * RenderSettings.LENS_FALLOFF.factor())
                .putFloat(colorOffset * RenderSettings.LENS_FRINGE.factor());
        // Fraction of linear light redistributed, then the two filter radii in pixels at 1080p.
        switch (this) {
            case DIFFUSION -> dst.putFloat(.24f).putFloat(.23f).putFloat(8).putFloat(58);
            case ANAMORPHIC -> dst.putFloat(0).putFloat(.31f).putFloat(0).putFloat(88);
            default -> dst.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
        }
        // Vertical pupil stretch, pupil-edge feather, full-aperture field loss (stops), streak cooling.
        dst.putFloat(this == ANAMORPHIC ? 1.55f : 1).putFloat(this == SOFT_PUPIL ? .96f : 0)
                .putFloat(this == SOFT_PUPIL ? 1.1f : 0).putFloat(this == ANAMORPHIC ? .82f : 0);
        // Two reflected images: signed magnification, intensity and pupil radius (fraction of image height).
        // These are original stylized coating/pupil profiles, not measured commercial lens prescriptions.
        switch (this) {
            case WIDE       -> dst.putFloat(-.74f).putFloat(.36f).putFloat(.085f).putFloat(.008f);
            case FISHEYE    -> dst.putFloat(-.91f).putFloat(-.38f).putFloat(.11f).putFloat(.011f);
            case PORTRAIT   -> dst.putFloat(-.46f).putFloat(.28f).putFloat(.065f).putFloat(.009f);
            case SWIRL      -> dst.putFloat(-.88f).putFloat(.43f).putFloat(.13f).putFloat(.014f);
            case DIFFUSION  -> dst.putFloat(-.55f).putFloat(-.24f).putFloat(.095f).putFloat(.018f);
            case ANAMORPHIC -> dst.putFloat(-.72f).putFloat(.51f).putFloat(.10f).putFloat(.012f);
            case SOFT_PUPIL -> dst.putFloat(-.60f).putFloat(.31f).putFloat(.072f).putFloat(.016f);
            case OFF        -> dst.putFloat(-1).putFloat(1).putFloat(0).putFloat(0);
        }
        switch (this) {
            case PORTRAIT, DIFFUSION -> dst.putFloat(1).putFloat(.55f).putFloat(.28f);
            case WIDE, SWIRL, SOFT_PUPIL -> dst.putFloat(.35f).putFloat(1).putFloat(.60f);
            default -> dst.putFloat(.30f).putFloat(.65f).putFloat(1);
        }
        dst.putFloat(reflections ? 1 : 0);
        return dst.flip();
    }
}
