package top.ceroxe.mcvulkanrt.renderer;

/**
 * Immutable render-thread view state captured at the LevelRenderer boundary.
 *
 * <p>RT backend code must not retain Minecraft camera objects. They are mutable,
 * owned by the vanilla renderer, and their lifetime is tied to the render call.
 * This value object copies only the small set of primitive facts the native path
 * needs to make a frame-output decision.</p>
 */
public record RendererFrameState(
        long sequence,
        boolean valid,
        int targetWidth,
        int targetHeight,
        double cameraX,
        double cameraY,
        double cameraZ,
        float cameraPitch,
        float cameraYaw,
        float projection00,
        float projection11,
        float projection22,
        float projection23,
        float projection32,
        float projection33,
        boolean renderBlockOutline,
        boolean renderBlockEntities
) {
    private static final RendererFrameState UNAVAILABLE = new RendererFrameState(
            0L,
            false,
            0,
            0,
            0.0D,
            0.0D,
            0.0D,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            0.0F,
            false,
            false
    );

    public RendererFrameState {
        if (sequence < 0L) {
            throw new IllegalArgumentException("sequence must not be negative");
        }
        if (valid) {
            requirePositive(targetWidth, "targetWidth");
            requirePositive(targetHeight, "targetHeight");
            requireFinite(cameraX, "cameraX");
            requireFinite(cameraY, "cameraY");
            requireFinite(cameraZ, "cameraZ");
            requireFinite(cameraPitch, "cameraPitch");
            requireFinite(cameraYaw, "cameraYaw");
            requireFinite(projection00, "projection00");
            requireFinite(projection11, "projection11");
            requireFinite(projection22, "projection22");
            requireFinite(projection23, "projection23");
            requireFinite(projection32, "projection32");
            requireFinite(projection33, "projection33");
        } else {
            targetWidth = 0;
            targetHeight = 0;
        }
    }

    public static RendererFrameState unavailable() {
        return UNAVAILABLE;
    }

    public static RendererFrameState unavailable(long sequence) {
        return new RendererFrameState(
                sequence,
                false,
                0,
                0,
                0.0D,
                0.0D,
                0.0D,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                false,
                false
        );
    }

    public String asLogFragment() {
        if (!valid) {
            return "frameState=unavailable, frameStateSeq=" + sequence;
        }
        return "frameStateSeq=" + sequence
                + ", frameTarget=" + targetWidth + "x" + targetHeight
                + ", camera=(" + cameraX + ", " + cameraY + ", " + cameraZ + ")"
                + ", cameraPitch=" + cameraPitch
                + ", cameraYaw=" + cameraYaw
                + ", renderBlockOutline=" + renderBlockOutline
                + ", renderBlockEntities=" + renderBlockEntities;
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }
}
