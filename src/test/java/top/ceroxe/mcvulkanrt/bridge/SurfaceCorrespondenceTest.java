package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.SurfaceCorrespondence.Decision;
import top.ceroxe.mcvulkanrt.bridge.SurfaceCorrespondence.Sample;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceCorrespondenceTest {
    private static final double RADIUS = 1.0 / 8.0;
    private static final long SCENE = 12, MATERIAL = 35;

    @Test void identicalAndNearbyCoplanarSamplesGiveSymmetricSupport() {
        var a = flat(2, 4, 6);
        var b = flat(2 + RADIUS / 2, 4, 6);
        var detail = SurfaceCorrespondence.analyze(a, b);
        assertEquals(Decision.MATCH, detail.decision());
        assertEquals(1.0, SurfaceCorrespondence.weight(a, a));
        assertEquals(0.75, detail.weight());
        assertEquals(detail.weight(), SurfaceCorrespondence.weight(b, a));
        assertEquals(detail.weight(), SurfaceCorrespondence.weight(
                a.x(), a.y(), a.z(), a.nx(), a.ny(), a.nz(), a.radius(), a.coverage(), a.confidence(), SCENE, MATERIAL,
                b.x(), b.y(), b.z(), b.nx(), b.ny(), b.nz(), b.radius(), b.coverage(), b.confidence(), SCENE, MATERIAL));
        assertEquals(0, detail.planeResidual());
        assertEquals(RADIUS / 2, detail.separation());
    }

    @Test void planeResidualGraduallyRemovesSupportInWorldUnits() {
        var a = flat(0, 0, 0);
        double tolerance = SurfaceCorrespondence.MAX_PLANE_RESIDUAL;
        double previous = 1.0;
        for (double fraction : new double[] {0.25, 0.5, 0.75, 0.9999}) {
            double residual = fraction * tolerance;
            var result = SurfaceCorrespondence.analyze(a, flat(0, residual, 0));
            assertEquals(Decision.MATCH, result.decision());
            assertEquals(tolerance, result.planeTolerance());
            assertEquals(residual, result.planeResidual());
            assertTrue(result.weight() > 0 && result.weight() < previous);
            previous = result.weight();
        }
        assertTrue(previous < 0.001);
        reject(Decision.PLANE_MISMATCH, a, flat(0, tolerance, 0));
    }

    @Test void rejectsAcrossSlopedPlanesEvenWhenOnlyOnePlaneDisagrees() {
        var a = flat(0, 0, 0);
        var b = new Sample(RADIUS / 2, 0, 0, 0.125, Math.sqrt(1 - 0.125 * 0.125), 0,
                RADIUS, 1, 1, SCENE, MATERIAL);
        var result = SurfaceCorrespondence.analyze(a, b);
        assertTrue(result.normalDot() > SurfaceCorrespondence.MIN_NORMAL_DOT);
        assertEquals(RADIUS / 16, result.planeResidual(), 1e-12);
        reject(Decision.PLANE_MISMATCH, a, b);
        reject(Decision.PLANE_MISMATCH, b, a);
    }

    @Test void rejectsOppositeAndObliqueNormalsEvenAtIdenticalPoints() {
        var a = flat(0, 0, 0);
        reject(Decision.NORMAL_MISMATCH, a, new Sample(0, 0, 0, 0, -1, 0,
                RADIUS, 1, 1, SCENE, MATERIAL));
        reject(Decision.NORMAL_MISMATCH, a, new Sample(0, 0, 0, 0.6, 0.8, 0,
                RADIUS, 1, 1, SCENE, MATERIAL));
    }

    @Test void angularTaperApproachesZeroAtTheDirectionalCutoff() {
        var a = flat(0, 0, 0);
        double cutoff = SurfaceCorrespondence.MIN_NORMAL_DOT;
        double previous = 1;
        for (double dot : new double[] {0.995, 0.99, cutoff + 1e-6}) {
            var b = new Sample(0, 0, 0, Math.sqrt(1 - dot * dot), dot, 0, RADIUS, 1, 1, SCENE, MATERIAL);
            double weight = SurfaceCorrespondence.weight(a, b);
            assertTrue(weight > 0 && weight < previous);
            previous = weight;
        }
        assertTrue(previous < 0.001);
        double below = cutoff - 1e-6;
        reject(Decision.NORMAL_MISMATCH, a, new Sample(0, 0, 0, Math.sqrt(1 - below * below), below, 0,
                RADIUS, 1, 1, SCENE, MATERIAL));
    }

    @Test void largeGrazingFootprintCannotExpandSupportOrPlaneToleranceWithoutLimit() {
        double limit = SurfaceCorrespondence.MAX_FOOTPRINT_RADIUS;
        double tilt = Math.sqrt(0.5);
        var a = new Sample(0, 0, 0, tilt, tilt, 0, limit, 1, 1, SCENE, MATERIAL);
        var b = new Sample(0, 0, limit / 2, tilt, tilt, 0, limit, 1, 1, SCENE, MATERIAL);
        assertEquals(0.75, SurfaceCorrespondence.weight(a, b), 1e-12);
        reject(Decision.FOOTPRINT_TOO_LARGE, a, new Sample(0, 0, 0, tilt, tilt, 0,
                Math.nextUp(limit), 1, 1, SCENE, MATERIAL));
        reject(Decision.OUTSIDE_FOOTPRINT, a, new Sample(0, 0, limit, tilt, tilt, 0,
                limit, 1, 1, SCENE, MATERIAL));

        var large = flat(0, 0, 0, limit, 1, 1, SCENE, MATERIAL);
        reject(Decision.PLANE_MISMATCH, large, flat(0, 2 * SurfaceCorrespondence.MAX_PLANE_RESIDUAL, 0,
                limit, 1, 1, SCENE, MATERIAL));
        double small = 1.0 / 128;
        reject(Decision.OUTSIDE_FOOTPRINT, large, flat(small, 0, 0, small, 1, 1, SCENE, MATERIAL));
        reject(Decision.OUTSIDE_FOOTPRINT, large, flat(small * 0.75, 0, small * 0.75,
                small, 1, 1, SCENE, MATERIAL));
        double smallTolerance = small * SurfaceCorrespondence.RELATIVE_PLANE_TOLERANCE;
        var inside = SurfaceCorrespondence.analyze(large,
                flat(0, smallTolerance / 2, 0, small, 1, 1, SCENE, MATERIAL));
        assertEquals(smallTolerance, inside.planeTolerance());
        assertTrue(inside.weight() > 0);
        reject(Decision.PLANE_MISMATCH, large, flat(0, smallTolerance, 0, small, 1, 1, SCENE, MATERIAL));
    }

    @Test void coverageAndConfidenceAreConservativeContinuousFactors() {
        var a = flat(0, 0, 0);
        double floor = SurfaceCorrespondence.MIN_COVERAGE;
        reject(Decision.INSUFFICIENT_COVERAGE, a, flat(0, 0, 0, RADIUS, floor, 1, SCENE, MATERIAL));
        reject(Decision.INSUFFICIENT_COVERAGE, a, flat(0, 0, 0, RADIUS, 0, 1, SCENE, MATERIAL));
        assertEquals(0.25, SurfaceCorrespondence.weight(a,
                flat(0, 0, 0, RADIUS, (1 + floor) / 2, 0.5, SCENE, MATERIAL)));
        reject(Decision.NO_CONFIDENCE, a, flat(0, 0, 0, RADIUS, 1, 0, SCENE, MATERIAL));
    }

    @Test void generationAndMaterialAreHardRequirements() {
        var a = flat(0, 0, 0);
        reject(Decision.SCENE_MISMATCH, a, flat(0, 0, 0, RADIUS, 1, 1, SCENE + 1, MATERIAL));
        reject(Decision.MATERIAL_MISMATCH, a, flat(0, 0, 0, RADIUS, 1, 1, SCENE, MATERIAL + 1));
        var unknownScene = flat(0, 0, 0, RADIUS, 1, 1, SurfaceCorrespondence.UNKNOWN_TOKEN, MATERIAL);
        var unknownMaterial = flat(0, 0, 0, RADIUS, 1, 1, SCENE, SurfaceCorrespondence.UNKNOWN_TOKEN);
        reject(Decision.UNKNOWN_TOKEN, unknownScene, unknownScene);
        reject(Decision.UNKNOWN_TOKEN, unknownMaterial, unknownMaterial);
    }

    @Test void translatingAcrossNegativeFloorBoundariesDoesNotChangeSupport() {
        double offset = 1.0 / 32.0;
        var left = flat(-17 - offset, -12, -8);
        var right = flat(-17 + offset, -12, -8);
        assertEquals(-18, Math.floor(left.x()));
        assertEquals(-17, Math.floor(right.x()));
        double expected = SurfaceCorrespondence.weight(flat(1, 3, 2), flat(1 + 2 * offset, 3, 2));
        assertTrue(expected > 0);
        assertEquals(expected, SurfaceCorrespondence.weight(left, right));
        assertEquals(expected, SurfaceCorrespondence.weight(flat(-offset, -12, -8), flat(offset, -12, -8)));
    }

    @Test void rejectsInvalidSamplesAndNonFiniteInputsWithoutReturningNaN() {
        var a = flat(0, 0, 0);
        reject(Decision.INVALID_SAMPLE, a, null);
        for (double radius : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            reject(Decision.INVALID_SAMPLE, a, flat(0, 0, 0, radius, 1, 1, SCENE, MATERIAL));
        }
        for (double invalid : new double[] {-0.1, 1.1, Double.NaN, Double.NEGATIVE_INFINITY}) {
            reject(Decision.INVALID_SAMPLE, a, flat(0, 0, 0, RADIUS, invalid, 1, SCENE, MATERIAL));
            reject(Decision.INVALID_SAMPLE, a, flat(0, 0, 0, RADIUS, 1, invalid, SCENE, MATERIAL));
        }
        reject(Decision.INVALID_SAMPLE, a, flat(Double.NaN, 0, 0));
        reject(Decision.INVALID_SAMPLE, a, flat(0, 0, Double.POSITIVE_INFINITY));
        for (double ny : new double[] {0, 2, Double.NaN, Double.POSITIVE_INFINITY}) {
            reject(Decision.INVALID_SAMPLE, a, new Sample(0, 0, 0, 0, ny, 0, RADIUS, 1, 1, SCENE, MATERIAL));
        }
        reject(Decision.OUTSIDE_FOOTPRINT, flat(-Double.MAX_VALUE, 0, 0), flat(Double.MAX_VALUE, 0, 0));
    }

    @Test void acceptsRoundoffOnUnitNormalsButNotScaledVectors() {
        var a = flat(0, 0, 0);
        double error = SurfaceCorrespondence.NORMAL_LENGTH_SQUARED_TOLERANCE;
        var approximate = new Sample(0, SurfaceCorrespondence.MAX_PLANE_RESIDUAL / 2, 0, 0,
                Math.sqrt(1 + error / 2), 0, RADIUS, 1, 1, SCENE, MATERIAL);
        var result = SurfaceCorrespondence.analyze(a, approximate);
        assertEquals(Decision.MATCH, result.decision());
        assertEquals(1, result.normalDot(), 1e-12);
        assertEquals(SurfaceCorrespondence.MAX_PLANE_RESIDUAL / 2, result.planeResidual(), 1e-12);
        reject(Decision.INVALID_SAMPLE, a, new Sample(0, 0, 0, 0, Math.sqrt(1 + error * 2), 0,
                RADIUS, 1, 1, SCENE, MATERIAL));
    }

    private static Sample flat(double x, double y, double z) {
        return flat(x, y, z, RADIUS, 1, 1, SCENE, MATERIAL);
    }

    private static Sample flat(double x, double y, double z, double radius, double coverage, double confidence,
                               long scene, long material) {
        return new Sample(x, y, z, 0, 1, 0, radius, coverage, confidence, scene, material);
    }

    private static void reject(Decision expected, Sample a, Sample b) {
        var result = SurfaceCorrespondence.analyze(a, b);
        assertEquals(expected, result.decision());
        assertEquals(0, result.weight());
        assertEquals(result.weight(), SurfaceCorrespondence.weight(a, b));
    }
}
