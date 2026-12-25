package top.ceroxe.mcvulkanrt.bridge;

/**
 * Tests whether two authored geometric receiver samples can share local support.
 * Both points and oriented unit normals must be in the same world coordinate system;
 * lengths are in world units (blocks in Minecraft), not ray distance or reverse-Z.
 * This is a local eligibility test, not a persistent surface ID or an occlusion test.
 *
 * <p>Callers supply the geometry and provenance. The RT NORMAL_DISTANCE attachment
 * contains a world-space shading normal and ray distance, not an authored geometric
 * normal. The display raster receiver-motion RG channels encode displacement or an
 * oblique face, plus a face/support code. Neither is a CPU world-plane or token buffer.
 */
public final class SurfaceCorrespondence {
    public static final double MAX_FOOTPRINT_RADIUS = 1.0 / 4.0;
    public static final double MAX_PLANE_RESIDUAL = 1.0 / 256.0;
    public static final double RELATIVE_PLANE_TOLERANCE = 1.0 / 8.0;
    public static final double MIN_NORMAL_DOT = 0.98;
    public static final double MIN_COVERAGE = 1.0 / 8.0;
    public static final double NORMAL_LENGTH_SQUARED_TOLERANCE = 1e-4;
    public static final long UNKNOWN_TOKEN = 0;

    private SurfaceCorrespondence() {}

    /**
     * Coverage and confidence are fractions in [0, 1]. A matching scene generation
     * and material are both required; zero means unknown in either token domain.
     */
    public record Sample(double x, double y, double z, double nx, double ny, double nz,
                         double radius, double coverage, double confidence,
                         long sceneToken, long materialToken) {}

    public enum Decision {
        MATCH, INVALID_SAMPLE, UNKNOWN_TOKEN, SCENE_MISMATCH, MATERIAL_MISMATCH,
        FOOTPRINT_TOO_LARGE, INSUFFICIENT_COVERAGE, NO_CONFIDENCE,
        NORMAL_MISMATCH, OUTSIDE_FOOTPRINT, PLANE_MISMATCH
    }

    /** Unreached measurements are NaN; separation and plane residual are world lengths. */
    public record Detail(Decision decision, double weight, double supportRadius, double normalDot,
                         double separation, double planeResidual, double planeTolerance) {}

    /**
     * Allocation-free primitive path; the input layout is the same as {@link Sample}.
     * Both radii must be positive and at most {@link #MAX_FOOTPRINT_RADIUS}. The
     * distance between points must be strictly inside both radii. Both absolute
     * point-to-plane residuals must be less than the smaller of the absolute cap
     * and {@link #RELATIVE_PLANE_TOLERANCE} times the smaller radius. The directed
     * normal dot and both coverages must strictly exceed their respective minima.
     * The returned support is symmetric, in [0, 1], and tapers continuously
     * with distance, residual, normal agreement, coverage and confidence.
     */
    public static double weight(double ax, double ay, double az, double anx, double any, double anz,
                                double aRadius, double aCoverage, double aConfidence, long aScene, long aMaterial,
                                double bx, double by, double bz, double bnx, double bny, double bnz,
                                double bRadius, double bCoverage, double bConfidence, long bScene, long bMaterial) {
        return evaluate(ax, ay, az, anx, any, anz, aRadius, aCoverage, aConfidence, aScene, aMaterial,
                bx, by, bz, bnx, bny, bnz, bRadius, bCoverage, bConfidence, bScene, bMaterial, null);
    }

    /** Allocation-free when the samples are already available. Null samples have no support. */
    public static double weight(Sample a, Sample b) {
        return evaluate(a, b, null);
    }

    /** Optional diagnostic path using the same evaluator as the fast path. */
    public static Detail analyze(Sample a, Sample b) {
        var measures = new Measurements();
        double weight = evaluate(a, b, measures);
        return new Detail(measures.decision, weight, measures.radius, measures.normalDot,
                measures.separation, measures.residual, measures.tolerance);
    }

    private static double evaluate(Sample a, Sample b, Measurements measures) {
        if (a == null || b == null) return finish(measures, Decision.INVALID_SAMPLE, 0);
        return evaluate(a.x, a.y, a.z, a.nx, a.ny, a.nz, a.radius, a.coverage, a.confidence,
                a.sceneToken, a.materialToken, b.x, b.y, b.z, b.nx, b.ny, b.nz, b.radius,
                b.coverage, b.confidence, b.sceneToken, b.materialToken, measures);
    }

    private static double evaluate(double ax, double ay, double az, double anx, double any, double anz,
                                   double aRadius, double aCoverage, double aConfidence, long aScene, long aMaterial,
                                   double bx, double by, double bz, double bnx, double bny, double bnz,
                                   double bRadius, double bCoverage, double bConfidence, long bScene, long bMaterial,
                                   Measurements measures) {
        double aLengthSquared = dot(anx, any, anz, anx, any, anz);
        double bLengthSquared = dot(bnx, bny, bnz, bnx, bny, bnz);
        if (!valid(ax, ay, az, aLengthSquared, aRadius, aCoverage, aConfidence)
                || !valid(bx, by, bz, bLengthSquared, bRadius, bCoverage, bConfidence)) {
            return finish(measures, Decision.INVALID_SAMPLE, 0);
        }
        if (aScene == UNKNOWN_TOKEN || bScene == UNKNOWN_TOKEN
                || aMaterial == UNKNOWN_TOKEN || bMaterial == UNKNOWN_TOKEN) {
            return finish(measures, Decision.UNKNOWN_TOKEN, 0);
        }
        if (aScene != bScene) return finish(measures, Decision.SCENE_MISMATCH, 0);
        if (aMaterial != bMaterial) return finish(measures, Decision.MATERIAL_MISMATCH, 0);
        // A grazing projection must not qualify simply by inflating its world-space footprint.
        if (Math.max(aRadius, bRadius) > MAX_FOOTPRINT_RADIUS) {
            return finish(measures, Decision.FOOTPRINT_TOO_LARGE, 0);
        }
        double coverage = Math.min(aCoverage, bCoverage);
        if (coverage <= MIN_COVERAGE) return finish(measures, Decision.INSUFFICIENT_COVERAGE, 0);
        double confidence = Math.min(aConfidence, bConfidence);
        if (confidence == 0) return finish(measures, Decision.NO_CONFIDENCE, 0);

        double aLength = Math.sqrt(aLengthSquared);
        double bLength = Math.sqrt(bLengthSquared);
        double rawNormalDot = dot(anx, any, anz, bnx, bny, bnz);
        double normalDot = Math.clamp(rawNormalDot / (aLength * bLength), -1.0, 1.0);
        double radius = Math.min(aRadius, bRadius);
        if (measures != null) {
            measures.radius = radius;
            measures.normalDot = normalDot;
        }
        if (normalDot <= MIN_NORMAL_DOT) return finish(measures, Decision.NORMAL_MISMATCH, 0);

        // Use relative displacement, never an absolute plane constant or a quantized grid phase.
        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double rx = dx / radius, ry = dy / radius, rz = dz / radius;
        double separationRatioSquared = dot(rx, ry, rz, rx, ry, rz);
        if (measures != null) measures.separation = Math.hypot(Math.hypot(dx, dy), dz);
        if (separationRatioSquared >= 1.0) return finish(measures, Decision.OUTSIDE_FOOTPRINT, 0);

        // Test each sample against the other's plane, especially when slanted normals differ slightly.
        double relativeResidual = Math.max(Math.abs(dot(anx, any, anz, rx, ry, rz)) / aLength,
                Math.abs(dot(bnx, bny, bnz, rx, ry, rz)) / bLength);
        double residual = relativeResidual * radius;
        if (measures != null) {
            measures.residual = residual;
            measures.tolerance = Math.min(MAX_PLANE_RESIDUAL, radius * RELATIVE_PLANE_TOLERANCE);
        }
        // The ratio form also handles positive radii whose relative tolerance rounds to zero.
        double planeRatio = Math.max(residual / MAX_PLANE_RESIDUAL,
                relativeResidual / RELATIVE_PLANE_TOLERANCE);
        if (planeRatio >= 1.0) return finish(measures, Decision.PLANE_MISMATCH, 0);

        // Continuous tapers to zero at the local geometric, directional and coverage limits.
        double weight = (1.0 - separationRatioSquared) * (1.0 - planeRatio)
                * ((normalDot - MIN_NORMAL_DOT) / (1.0 - MIN_NORMAL_DOT))
                * ((coverage - MIN_COVERAGE) / (1.0 - MIN_COVERAGE)) * confidence;
        return finish(measures, Decision.MATCH, weight);
    }

    private static boolean valid(double x, double y, double z, double lengthSquared,
                                 double radius, double coverage, double confidence) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(lengthSquared - 1.0) <= NORMAL_LENGTH_SQUARED_TOLERANCE
                && radius > 0 && Double.isFinite(radius)
                && coverage >= 0 && coverage <= 1 && confidence >= 0 && confidence <= 1;
    }

    private static double dot(double ax, double ay, double az, double bx, double by, double bz) {
        return ax * bx + ay * by + az * bz;
    }

    private static double finish(Measurements measures, Decision decision, double weight) {
        if (measures != null) measures.decision = decision;
        return weight;
    }

    private static final class Measurements {
        Decision decision;
        double radius = Double.NaN;
        double normalDot = Double.NaN;
        double separation = Double.NaN;
        double residual = Double.NaN;
        double tolerance = Double.NaN;
    }
}
