package top.ceroxe.mcvulkanrt.integration.environment;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import top.ceroxe.rt.renderer.api.CameraState;

/**
 * Losslessly translates the final vanilla level projection when it is still a rigid camera
 * transform over the captured perspective projection.
 *
 * <p>Minecraft applies hurt/view bob as a camera-space affine transform after constructing the
 * perspective matrix.  That transform is representable by the public camera basis contract.  The
 * portal/nausea path additionally applies a rotated non-uniform clip-space scale; that transform
 * is intentionally rejected because reducing it to an orthonormal basis would change rays.</p>
 */
public final class RtFinalProjectionTranslator {
    private static final float AFFINE_EPSILON = 2.0E-4F;
    private static final float ORTHONORMAL_EPSILON = 2.0E-3F;

    private RtFinalProjectionTranslator() {
    }

    public static Result translate(
            CameraState baseCamera,
            Matrix4fc baseProjection,
            Matrix4fc finalProjection,
            Matrix4fc baseViewRotation
    ) {
        if (baseCamera == null || baseProjection == null || finalProjection == null
                || baseViewRotation == null) {
            return Result.blocked("PROJECTION_INPUT_NULL");
        }
        if (!finite(baseViewRotation)) return Result.blocked("BASE_VIEW_NON_FINITE");
        if (!isRigidAffine(baseViewRotation)) return Result.blocked("BASE_VIEW_NON_RIGID");
        Matrix4f cameraSpaceTransform;
        try {
            cameraSpaceTransform = new Matrix4f(baseProjection).invert().mul(finalProjection);
        } catch (RuntimeException failure) {
            return Result.blocked("PROJECTION_INVERSION_FAILED");
        }
        if (!finite(cameraSpaceTransform)) return Result.blocked("PROJECTION_NON_FINITE");
        if (!isRigidAffine(cameraSpaceTransform)) {
            return Result.blocked("PROJECTION_NON_RIGID_WARP");
        }

        Matrix4f effectiveView = new Matrix4f(cameraSpaceTransform).mul(baseViewRotation);
        if (!finite(effectiveView)) return Result.blocked("EFFECTIVE_VIEW_NON_FINITE");
        Matrix4f inverseView;
        try {
            inverseView = new Matrix4f(effectiveView).invert();
        } catch (RuntimeException failure) {
            return Result.blocked("EFFECTIVE_VIEW_INVERSION_FAILED");
        }
        Vector3f forward = inverseView.transformDirection(new Vector3f(0.0F, 0.0F, -1.0F));
        Vector3f right = inverseView.transformDirection(new Vector3f(1.0F, 0.0F, 0.0F));
        Vector3f up = inverseView.transformDirection(new Vector3f(0.0F, 1.0F, 0.0F));
        Vector3f positionOffset = inverseView.transformPosition(new Vector3f());
        if (!finite(forward) || !finite(right) || !finite(up) || !finite(positionOffset)) {
            return Result.blocked("EFFECTIVE_CAMERA_NON_FINITE");
        }
        try {
            CameraState translated = CameraState.explicitBasis(
                            baseCamera.x() + positionOffset.x(),
                            baseCamera.y() + positionOffset.y(),
                            baseCamera.z() + positionOffset.z())
                    .forward(forward.x(), forward.y(), forward.z())
                    .right(right.x(), right.y(), right.z())
                    .up(up.x(), up.y(), up.z())
                    .projectionTangents(baseCamera.tanHalfFovX(), baseCamera.tanHalfFovY())
                    .build();
            return Result.success(translated);
        } catch (RuntimeException failure) {
            return Result.blocked("TRANSLATED_CAMERA_INVALID");
        }
    }

    private static boolean isRigidAffine(Matrix4fc matrix) {
        if (Math.abs(matrix.m03()) > AFFINE_EPSILON
                || Math.abs(matrix.m13()) > AFFINE_EPSILON
                || Math.abs(matrix.m23()) > AFFINE_EPSILON
                || Math.abs(matrix.m33() - 1.0F) > AFFINE_EPSILON) {
            return false;
        }
        Vector3f x = matrix.transformDirection(new Vector3f(1.0F, 0.0F, 0.0F));
        Vector3f y = matrix.transformDirection(new Vector3f(0.0F, 1.0F, 0.0F));
        Vector3f z = matrix.transformDirection(new Vector3f(0.0F, 0.0F, 1.0F));
        if (!finite(x) || !finite(y) || !finite(z)) return false;
        return nearUnit(x) && nearUnit(y) && nearUnit(z)
                && Math.abs(x.dot(y)) <= ORTHONORMAL_EPSILON
                && Math.abs(x.dot(z)) <= ORTHONORMAL_EPSILON
                && Math.abs(y.dot(z)) <= ORTHONORMAL_EPSILON;
    }

    private static boolean nearUnit(Vector3f value) {
        return Math.abs(value.lengthSquared() - 1.0F) <= ORTHONORMAL_EPSILON;
    }

    private static boolean finite(Matrix4fc matrix) {
        return Float.isFinite(matrix.m00()) && Float.isFinite(matrix.m01())
                && Float.isFinite(matrix.m02()) && Float.isFinite(matrix.m03())
                && Float.isFinite(matrix.m10()) && Float.isFinite(matrix.m11())
                && Float.isFinite(matrix.m12()) && Float.isFinite(matrix.m13())
                && Float.isFinite(matrix.m20()) && Float.isFinite(matrix.m21())
                && Float.isFinite(matrix.m22()) && Float.isFinite(matrix.m23())
                && Float.isFinite(matrix.m30()) && Float.isFinite(matrix.m31())
                && Float.isFinite(matrix.m32()) && Float.isFinite(matrix.m33());
    }

    private static boolean finite(Vector3f value) {
        return Float.isFinite(value.x()) && Float.isFinite(value.y()) && Float.isFinite(value.z());
    }

    public record Result(CameraState camera, String blocker) {
        static Result success(CameraState camera) {
            return new Result(camera, null);
        }

        static Result blocked(String blocker) {
            return new Result(null, blocker);
        }

        public boolean accepted() {
            return camera != null;
        }
    }
}
