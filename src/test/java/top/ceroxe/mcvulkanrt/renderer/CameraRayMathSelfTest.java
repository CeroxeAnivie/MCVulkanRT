package top.ceroxe.mcvulkanrt.renderer;

public final class CameraRayMathSelfTest {
    private static final float EPSILON = 1.0e-4F;

    private CameraRayMathSelfTest() {
    }

    public static void main(String[] args) {
        projectionScaleMatchesShaderRaygenContract();
        pixelCenterNdcMatchesShaderConvention();
        keepsValidVerticalProjectionWhenHorizontalProjectionIsBad();
        rejectsInvalidRayDirectionsAtTheValueBoundary();
        rejectsMirroredCameraBasisAtFrameBoundary();
        System.out.println("CameraRayMathSelfTest passed");
    }

    private static void projectionScaleMatchesShaderRaygenContract() {
        RendererFrameState frame = frameState(
                1L,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                0.97427857F,
                1.7320508F
        );

        CameraRayMath.RayScale scale = CameraRayMath.rayScale(frame, 1920, 1080);
        require(scale.horizontalFromProjection(), "horizontal scale should come from projection m00");
        require(scale.verticalFromProjection(), "vertical scale should come from projection m11");
        requireNear(scale.horizontalTan(), 1.0264F, "horizontal tan");
        requireNear(scale.verticalTan(), 0.57735026F, "vertical tan");

        requireDirection(
                CameraRayMath.screenRay(frame, 0.0F, 0.0F, scale),
                0.0F,
                0.0F,
                -1.0F,
                "center ray"
        );
        require(CameraRayMath.screenRay(frame, 1.0F, 0.0F, scale).x() > 0.0F,
                "right NDC should lean toward captured cameraRight");
        require(CameraRayMath.screenRay(frame, 0.0F, 1.0F, scale).y() > 0.0F,
                "top NDC should lean toward captured cameraUp");
    }

    private static void pixelCenterNdcMatchesShaderConvention() {
        int width = 1280;
        int height = 720;
        RendererFrameState frame = frameState(
                2L,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                0.97427857F,
                1.7320508F
        );
        CameraRayMath.RayScale scale = CameraRayMath.rayScale(frame, width, height);

        CameraRayMath.RayDirection topLeft = rayForPixel(frame, scale, 0, 0, width, height);
        CameraRayMath.RayDirection bottomRight = rayForPixel(frame, scale, width - 1, height - 1, width, height);
        require(topLeft.x() < 0.0F, "leftmost pixel center should lean left");
        require(topLeft.y() > 0.0F, "top pixel center should lean up");
        require(bottomRight.x() > 0.0F, "rightmost pixel center should lean right");
        require(bottomRight.y() < 0.0F, "bottom pixel center should lean down");
        requireUnit(topLeft, "top-left ray");
        requireUnit(bottomRight, "bottom-right ray");
    }

    private static void keepsValidVerticalProjectionWhenHorizontalProjectionIsBad() {
        RendererFrameState frame = frameState(
                3L,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                Float.NaN,
                1.7320508F
        );

        CameraRayMath.RayScale scale = CameraRayMath.rayScale(frame, 2560, 1080);
        require(!scale.horizontalFromProjection(), "bad m00 should not poison horizontal scale");
        require(scale.verticalFromProjection(), "valid m11 should keep vanilla vertical FOV");
        requireNear(scale.verticalTan(), 0.57735026F, "vertical projection tan");
        requireNear(scale.horizontalTan(), scale.verticalTan() * (2560.0F / 1080.0F),
                "horizontal fallback should derive from valid vertical projection and output aspect");
    }

    private static void rejectsInvalidRayDirectionsAtTheValueBoundary() {
        expectFailure(() -> new CameraRayMath.RayDirection(2.0F, 0.0F, 0.0F));
        expectFailure(() -> new CameraRayMath.RayDirection(Float.NaN, 0.0F, 1.0F));
        new CameraRayMath.RayDirection(0.0F, 0.0F, -1.0F);
    }

    private static void rejectsMirroredCameraBasisAtFrameBoundary() {
        expectFailure(() -> frameState(
                4L,
                0.0F,
                0.0F,
                -1.0F,
                -1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                0.97427857F,
                1.7320508F
        ));
    }

    private static CameraRayMath.RayDirection rayForPixel(
            RendererFrameState frame,
            CameraRayMath.RayScale scale,
            int pixelX,
            int pixelY,
            int width,
            int height
    ) {
        float ndcX = (((pixelX + 0.5F) / width) * 2.0F) - 1.0F;
        float ndcY = 1.0F - (((pixelY + 0.5F) / height) * 2.0F);
        return CameraRayMath.screenRay(frame, ndcX, ndcY, scale);
    }

    private static RendererFrameState frameState(
            long sequence,
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ,
            float projection00,
            float projection11
    ) {
        return new RendererFrameState(
                sequence,
                true,
                1920,
                1080,
                0.0D,
                64.0D,
                0.0D,
                0.0F,
                0.0F,
                forwardX,
                forwardY,
                forwardZ,
                rightX,
                rightY,
                rightZ,
                upX,
                upY,
                upZ,
                projection00,
                projection11,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static void requireDirection(
            CameraRayMath.RayDirection actual,
            float expectedX,
            float expectedY,
            float expectedZ,
            String label
    ) {
        requireNear(actual.x(), expectedX, label + ".x");
        requireNear(actual.y(), expectedY, label + ".y");
        requireNear(actual.z(), expectedZ, label + ".z");
        requireUnit(actual, label);
    }

    private static void requireUnit(CameraRayMath.RayDirection ray, String label) {
        float lengthSquared = ray.x() * ray.x() + ray.y() * ray.y() + ray.z() * ray.z();
        require(Math.abs(lengthSquared - 1.0F) <= 1.0e-3F, label + " should be normalized");
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure did not occur");
    }

    private static void requireNear(float actual, float expected, String message) {
        require(Math.abs(actual - expected) <= EPSILON, message + ": expected=" + expected + ", actual=" + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
