package top.ceroxe.mcvulkanrt.integration.actor;

/** Small allocation-free affine math boundary between JOML's column-major capture and API rows. */
final class RtActorAffineMath {
    private RtActorAffineMath() {
    }

    static void rootWorld(RtActorPublishedFrame frame, int submission, float[] out) {
        fromJoml(frame, submission, true, out);
        out[3] += (float) frame.cameraX();
        out[7] += (float) frame.cameraY();
        out[11] += (float) frame.cameraZ();
    }

    static void rootRelative(RtActorPublishedFrame frame, int submission, float[] out) {
        fromJoml(frame, submission, true, out);
    }

    static void partRelative(RtActorPublishedFrame frame, int part, float[] out) {
        // JOML stores columns contiguously; AffineTransform uses semantic rows.
        out[0] = frame.partTransformElement(part, 0);
        out[1] = frame.partTransformElement(part, 4);
        out[2] = frame.partTransformElement(part, 8);
        out[3] = frame.partTransformElement(part, 12);
        out[4] = frame.partTransformElement(part, 1);
        out[5] = frame.partTransformElement(part, 5);
        out[6] = frame.partTransformElement(part, 9);
        out[7] = frame.partTransformElement(part, 13);
        out[8] = frame.partTransformElement(part, 2);
        out[9] = frame.partTransformElement(part, 6);
        out[10] = frame.partTransformElement(part, 10);
        out[11] = frame.partTransformElement(part, 14);
    }

    static boolean invert(float[] value, float[] out) {
        float a00 = value[0], a01 = value[1], a02 = value[2];
        float a10 = value[4], a11 = value[5], a12 = value[6];
        float a20 = value[8], a21 = value[9], a22 = value[10];
        float c00 = a11 * a22 - a12 * a21;
        float c10 = a12 * a20 - a10 * a22;
        float c20 = a10 * a21 - a11 * a20;
        float determinant = a00 * c00 + a01 * c10 + a02 * c20;
        if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0E-8F) return false;
        float inv = 1.0F / determinant;
        out[0] = c00 * inv;
        out[1] = (a02 * a21 - a01 * a22) * inv;
        out[2] = (a01 * a12 - a02 * a11) * inv;
        out[4] = (a12 * a20 - a10 * a22) * inv;
        out[5] = (a00 * a22 - a02 * a20) * inv;
        out[6] = (a02 * a10 - a00 * a12) * inv;
        out[8] = c20 * inv;
        out[9] = (a01 * a20 - a00 * a21) * inv;
        out[10] = (a00 * a11 - a01 * a10) * inv;
        float tx = value[3], ty = value[7], tz = value[11];
        out[3] = -(out[0] * tx + out[1] * ty + out[2] * tz);
        out[7] = -(out[4] * tx + out[5] * ty + out[6] * tz);
        out[11] = -(out[8] * tx + out[9] * ty + out[10] * tz);
        return finite(out);
    }

    static void multiply(float[] left, float[] right, float[] out) {
        float l00 = left[0], l01 = left[1], l02 = left[2], l03 = left[3];
        float l10 = left[4], l11 = left[5], l12 = left[6], l13 = left[7];
        float l20 = left[8], l21 = left[9], l22 = left[10], l23 = left[11];
        float r00 = right[0], r01 = right[1], r02 = right[2], r03 = right[3];
        float r10 = right[4], r11 = right[5], r12 = right[6], r13 = right[7];
        float r20 = right[8], r21 = right[9], r22 = right[10], r23 = right[11];
        out[0] = l00 * r00 + l01 * r10 + l02 * r20;
        out[1] = l00 * r01 + l01 * r11 + l02 * r21;
        out[2] = l00 * r02 + l01 * r12 + l02 * r22;
        out[3] = l00 * r03 + l01 * r13 + l02 * r23 + l03;
        out[4] = l10 * r00 + l11 * r10 + l12 * r20;
        out[5] = l10 * r01 + l11 * r11 + l12 * r21;
        out[6] = l10 * r02 + l11 * r12 + l12 * r22;
        out[7] = l10 * r03 + l11 * r13 + l12 * r23 + l13;
        out[8] = l20 * r00 + l21 * r10 + l22 * r20;
        out[9] = l20 * r01 + l21 * r11 + l22 * r21;
        out[10] = l20 * r02 + l21 * r12 + l22 * r22;
        out[11] = l20 * r03 + l21 * r13 + l22 * r23 + l23;
    }

    static boolean same(float[] left, int leftOffset, float[] right, int rightOffset, int length) {
        for (int i = 0; i < length; i++) {
            if (Float.floatToRawIntBits(left[leftOffset + i])
                    != Float.floatToRawIntBits(right[rightOffset + i])) return false;
        }
        return true;
    }

    static boolean sameDerivedPose(
            float[] left, int leftOffset, float[] right, int rightOffset, int length
    ) {
        for (int i = 0; i < length; i++) {
            float first = left[leftOffset + i];
            float second = right[rightOffset + i];
            if (Float.floatToRawIntBits(first) == Float.floatToRawIntBits(second)) continue;
            float scale = Math.max(Math.abs(first), Math.abs(second));
            float tolerance = Math.max(1.0E-6F, Math.ulp(scale) * 8.0F);
            if (Math.abs(first - second) > tolerance) return false;
        }
        return true;
    }

    static boolean finite(float[] values) {
        for (float value : values) if (!Float.isFinite(value)) return false;
        return true;
    }

    private static void fromJoml(
            RtActorPublishedFrame frame, int submission, boolean root, float[] out
    ) {
        if (!root) throw new AssertionError("only roots are captured from a submission");
        out[0] = frame.rootTransformElement(submission, 0);
        out[1] = frame.rootTransformElement(submission, 4);
        out[2] = frame.rootTransformElement(submission, 8);
        out[3] = frame.rootTransformElement(submission, 12);
        out[4] = frame.rootTransformElement(submission, 1);
        out[5] = frame.rootTransformElement(submission, 5);
        out[6] = frame.rootTransformElement(submission, 9);
        out[7] = frame.rootTransformElement(submission, 13);
        out[8] = frame.rootTransformElement(submission, 2);
        out[9] = frame.rootTransformElement(submission, 6);
        out[10] = frame.rootTransformElement(submission, 10);
        out[11] = frame.rootTransformElement(submission, 14);
    }
}
