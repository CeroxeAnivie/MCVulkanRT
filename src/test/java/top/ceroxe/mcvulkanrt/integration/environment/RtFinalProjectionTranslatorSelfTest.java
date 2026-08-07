package top.ceroxe.mcvulkanrt.integration.environment;

import org.joml.Matrix4f;
import top.ceroxe.rt.renderer.api.CameraState;

/** CPU Oracle for the lossless final-projection translation boundary. */
public final class RtFinalProjectionTranslatorSelfTest {
    private RtFinalProjectionTranslatorSelfTest() {
    }

    public static void main(String[] arguments) {
        rigidBobRoundTripsToCameraState();
        nonIdentityBaseViewRotationIsPreserved();
        nonRigidProjectionWarpFailsClosed();
        nonFiniteProjectionFailsClosed();
        System.out.println("G12_FINAL_PROJECTION_TRANSLATOR_PASS");
    }

    private static void rigidBobRoundTripsToCameraState() {
        CameraState base = CameraState.explicitBasis(10.0, 64.0, -4.0)
                .forward(0.0F, 0.0F, -1.0F)
                .right(1.0F, 0.0F, 0.0F)
                .up(0.0F, 1.0F, 0.0F)
                .projectionTangents(1.2F, 0.8F)
                .build();
        Matrix4f baseProjection = new Matrix4f().perspective(
                (float) Math.toRadians(70.0), 16.0F / 9.0F, 0.05F, 1024.0F
        );
        Matrix4f bob = new Matrix4f()
                .translate(0.15F, -0.25F, 0.4F)
                .rotateY((float) Math.toRadians(7.0))
                .rotateX((float) Math.toRadians(-3.0));
        Matrix4f finalProjection = new Matrix4f(baseProjection).mul(bob);
        RtFinalProjectionTranslator.Result result = RtFinalProjectionTranslator.translate(
                base, baseProjection, finalProjection, new Matrix4f()
        );
        check(result.accepted(), "rigid bob was rejected: " + result.blocker());
        CameraState translated = result.camera();
        check(close(translated.x(), 9.8998657241) && close(translated.y(), 64.2713927031)
                        && close(translated.z(), -4.4016460776),
                "camera-space translation was not inverted into world position: " + translated);
        check(close(translated.tanHalfFovX(), base.tanHalfFovX())
                        && close(translated.tanHalfFovY(), base.tanHalfFovY()),
                "rigid bob changed the perspective tangents");
        check(close(translated.forwardX(), 0.121869266F)
                        && close(translated.forwardY(), 0.051946115F)
                        && close(translated.forwardZ(), -0.9911863F),
                "rigid bob basis did not match inverse camera transform: " + translated);
    }

    private static void nonRigidProjectionWarpFailsClosed() {
        CameraState base = CameraState.explicitBasis(0.0, 0.0, 0.0)
                .forward(0.0F, 0.0F, -1.0F)
                .right(1.0F, 0.0F, 0.0F)
                .up(0.0F, 1.0F, 0.0F)
                .projectionTangents(1.0F, 1.0F)
                .build();
        Matrix4f projection = new Matrix4f().perspective(
                (float) Math.toRadians(60.0), 1.0F, 0.1F, 100.0F
        );
        Matrix4f warped = new Matrix4f(projection).mul(new Matrix4f().scale(1.25F, 1.0F, 1.0F));
        RtFinalProjectionTranslator.Result result = RtFinalProjectionTranslator.translate(
                base, projection, warped, new Matrix4f()
        );
        check(!result.accepted() && "PROJECTION_NON_RIGID_WARP".equals(result.blocker()),
                "non-rigid projection warp was accepted: " + result);
    }

    private static void nonIdentityBaseViewRotationIsPreserved() {
        CameraState base = CameraState.explicitBasis(0.0, 0.0, 0.0)
                .forward(0.0F, 0.0F, -1.0F)
                .right(1.0F, 0.0F, 0.0F)
                .up(0.0F, 1.0F, 0.0F)
                .projectionTangents(1.0F, 1.0F)
                .build();
        Matrix4f projection = new Matrix4f().perspective(
                (float) Math.toRadians(60.0), 1.0F, 0.1F, 100.0F
        );
        Matrix4f baseViewRotation = new Matrix4f().rotateY((float) Math.toRadians(30.0));
        RtFinalProjectionTranslator.Result result = RtFinalProjectionTranslator.translate(
                base, projection, projection, baseViewRotation
        );
        check(result.accepted(), "non-identity base view rotation was rejected: " + result.blocker());
        CameraState translated = result.camera();
        check(close(translated.forwardX(), 0.5F) && close(translated.forwardY(), 0.0F)
                        && close(translated.forwardZ(), -0.8660254F),
                "base view rotation was not reflected in the world-space basis: " + translated);
        check(close(translated.rightX(), 0.8660254F) && close(translated.rightZ(), 0.5F),
                "base view rotation produced the wrong right vector: " + translated);
    }

    private static void nonFiniteProjectionFailsClosed() {
        CameraState base = CameraState.explicitBasis(0.0, 0.0, 0.0)
                .forward(0.0F, 0.0F, -1.0F)
                .right(1.0F, 0.0F, 0.0F)
                .up(0.0F, 1.0F, 0.0F)
                .projectionTangents(1.0F, 1.0F)
                .build();
        Matrix4f projection = new Matrix4f().identity();
        projection.m00(Float.NaN);
        RtFinalProjectionTranslator.Result result = RtFinalProjectionTranslator.translate(
                base, projection, projection, new Matrix4f()
        );
        check(!result.accepted() && "PROJECTION_NON_FINITE".equals(result.blocker()),
                "non-finite projection did not fail closed: " + result);
    }

    private static boolean close(double actual, double expected) {
        return Math.abs(actual - expected) <= 2.0E-3;
    }

    private static boolean close(float actual, float expected) {
        return Math.abs(actual - expected) <= 2.0E-3F;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
