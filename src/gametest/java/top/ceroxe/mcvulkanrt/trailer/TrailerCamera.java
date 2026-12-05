package top.ceroxe.mcvulkanrt.trailer;

import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Smooth Catmull-Rom cinematic camera rail with shortest-arc yaw unwrapping and easing curves.
 * Read exclusively by TrailerCameraMixin inside src/gametest.
 */
public final class TrailerCamera {
    public enum Easing {
        LINEAR,
        SMOOTHSTEP,
        SINE_IN_OUT,
        EASE_OUT_CUBIC
    }

    public record Keyframe(double x, double y, double z, float yaw, float pitch) {
        public Vec3 pos() { return new Vec3(x, y, z); }
    }

    public record Pose(Vec3 position, float yaw, float pitch) {}

    private static volatile Pose activePose;

    private TrailerCamera() {}

    public static Pose activePose() {
        return activePose;
    }

    public static void setPose(Pose pose) {
        activePose = pose;
    }

    public static void clear() {
        activePose = null;
    }

    /** Evaluate a multi-keyframe Catmull-Rom rail at normalized progress u in [0, 1]. */
    public static Pose evaluate(List<Keyframe> keys, double rawU, Easing easing) {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("Camera rail requires at least one keyframe");
        }
        double u = applyEasing(Math.clamp(rawU, 0.0, 1.0), easing);
        if (keys.size() == 1) {
            Keyframe k = keys.getFirst();
            return new Pose(k.pos(), k.yaw(), k.pitch());
        }

        // Unwrap yaw angles continuously so crossing +/-180 deg never causes a 360 deg spin.
        int n = keys.size();
        double[] yaws = new double[n];
        yaws[0] = keys.getFirst().yaw();
        for (int i = 1; i < n; i++) {
            double delta = Mth.wrapDegrees(keys.get(i).yaw() - (float) yaws[i - 1]);
            yaws[i] = yaws[i - 1] + delta;
        }

        int segments = n - 1;
        double scaled = u * segments;
        int i1 = Math.min(segments - 1, (int) Math.floor(scaled));
        double t = scaled - i1;
        int i0 = Math.max(0, i1 - 1);
        int i2 = Math.min(n - 1, i1 + 1);
        int i3 = Math.min(n - 1, i1 + 2);

        Keyframe k0 = keys.get(i0), k1 = keys.get(i1), k2 = keys.get(i2), k3 = keys.get(i3);
        double x = catmullRom(k0.x(), k1.x(), k2.x(), k3.x(), t);
        double y = catmullRom(k0.y(), k1.y(), k2.y(), k3.y(), t);
        double z = catmullRom(k0.z(), k1.z(), k2.z(), k3.z(), t);
        float yaw = Mth.wrapDegrees((float) catmullRom(yaws[i0], yaws[i1], yaws[i2], yaws[i3], t));
        float pitch = (float) Math.clamp(catmullRom(k0.pitch(), k1.pitch(), k2.pitch(), k3.pitch(), t), -89.5, 89.5);
        return new Pose(new Vec3(x, y, z), yaw, pitch);
    }

    /** Compute Minecraft yaw/pitch looking from eye toward target (handy for locked-subject orbits). */
    public static Keyframe lookAt(double ex, double ey, double ez, double tx, double ty, double tz) {
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        return new Keyframe(ex, ey, ez, yaw, pitch);
    }

    private static double applyEasing(double u, Easing easing) {
        return switch (easing) {
            case LINEAR -> u;
            case SMOOTHSTEP -> u * u * (3.0 - 2.0 * u);
            case SINE_IN_OUT -> 0.5 - 0.5 * Math.cos(Math.PI * u);
            case EASE_OUT_CUBIC -> {
                double inv = 1.0 - u;
                yield 1.0 - inv * inv * inv;
            }
        };
    }

    private static double catmullRom(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        return 0.5 * (
                (2.0 * p1)
                + (-p0 + p2) * t
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
        );
    }
}
