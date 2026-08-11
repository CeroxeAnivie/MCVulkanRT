package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Arrays;

/** Adversarial classification, capability-loss and consumer-guard cases. */
final class RtSemanticContractSelfTestCases {
    private RtSemanticContractSelfTestCases() {
    }

    static void runAll() {
        publishedMatrixAndPublicProbeAreExact();
        inventoryIsExhaustiveAndDeterministic();
        expectedMappingsAndInputBlockersAreHonest();
        snapshotCapabilityLossAndCompletionAreMechanical();
        captureFirstG6OwnersPromoteInputsWithoutHidingPerformanceDebt();
        correctnessCapabilityLossFailsClosed();
        baselineMismatchFailsClosed();
        missingDuplicateAndUnknownAreGateFailures();
        malformedClassificationRowsAreRejected();
        blockedFeaturesCannotReachTheLaterCompiler();
        reportOwnsItsClassificationTable();
        performanceDebtDoesNotMasqueradeAsCorrectnessFailure();
    }

    static void publishedMatrixAndPublicProbeAreExact() {
        RtRendererCapabilityMatrix matrix = RtRendererCapabilityMatrix.audited102();
        check(matrix.probeStatus() == RtRendererCapabilityMatrix.ProbeStatus.PASSED,
                "audited matrix was not verified");
        check(RtRendererCapabilityMatrix.AUDITED_API_VERSION.equals(matrix.apiVersion()),
                "audited API version drifted");
        for (RtRendererCapability capability : RtRendererCapability.values()) {
            boolean expected = switch (capability) {
                case TEXTURE_SUBRESOURCE_PATCH,
                     SPRITE_ANIMATION_INDIRECTION,
                     INSTANCE_CUSTOM_PAYLOAD,
                     SKINNING_BUFFER -> false;
                default -> true;
            };
            check(matrix.supports(capability) == expected,
                    "1.0.2 capability fact drifted: " + capability);
            check(matrix.state(capability) != RtRendererCapabilityMatrix.CapabilityState.UNKNOWN,
                    "1.0.2 capability remained UNKNOWN: " + capability);
        }
        check(matrix.unknownCount() == 0, "published capability matrix is not closed");
        RtRendererCapabilityMatrix unknown = matrix.withUnknown(RtRendererCapability.TEXTURE_ASSET);
        check(unknown.state(RtRendererCapability.TEXTURE_ASSET)
                        == RtRendererCapabilityMatrix.CapabilityState.UNKNOWN,
                "fault injection did not create UNKNOWN capability evidence");
        RtSemanticGateReport unknownReport = RtSemanticGate.evaluate(unknown);
        check(unknownReport.gateFailed()
                        && unknownReport.blockedReasonCount(
                        RtSemanticBlockReason.API_CAPABILITY_UNKNOWN) == unknownReport.featureCount(),
                "UNKNOWN capability evidence did not fail the complete semantic gate");
        RtRendererCapabilityMatrix directProbe = RtRendererPublicApiProbe.probe("1.0.2");
        check(directProbe.equals(matrix), "public renderer-api contract probe diverged");
        RtSemanticGateReport production = RtSemanticGate.production();
        check(production.capabilityMatrix().probeStatus()
                        == RtRendererCapabilityMatrix.ProbeStatus.PASSED,
                "processed build metadata/public API production probe failed");
        check(production.fingerprint() == RtSemanticGate.auditedCaptureFirstG6().fingerprint(),
                "production and audited capture-first G6 reports diverged");
    }

    private static void inventoryIsExhaustiveAndDeterministic() {
        RtSemanticGateReport first = RtSemanticGate.auditedBaseScene();
        RtSemanticGateReport second = RtSemanticGate.evaluate(RtRendererCapabilityMatrix.audited102());
        check(first.classificationComplete() && first.scopePassed() && !first.gateFailed(),
                "complete G6 inventory failed its scope");
        check(!first.replacementReady(), "classification completion was misreported as cutover readiness");
        check(first.featureCount() == RtSemanticFeature.values().length,
                "feature cardinality diverged from the closed inventory");
        check(first.classifiedCount() == first.featureCount(), "not every feature was classified");
        check(first.supportedCount() + first.blockedCount() == first.featureCount(),
                "classified features were not exactly SUPPORTED or BLOCKED");
        check(first.unknownCount() == 0 && first.missingCount() == 0 && first.duplicateCount() == 0,
                "valid catalog contains structural debt");
        check(first.fingerprint() == second.fingerprint(), "classification fingerprint is unstable");

        int[] domainCounts = new int[RtSemanticDomain.values().length];
        for (RtSemanticFeature feature : RtSemanticFeature.values()) {
            domainCounts[feature.domain().ordinal()]++;
            RtSemanticClassification classification = first.classification(feature);
            check(classification != null && classification.feature() == feature,
                    "ordinal lookup returned a wrong feature");
            check(classification.verdict() != RtSemanticVerdict.UNKNOWN,
                    "catalog leaked UNKNOWN");
            check(classification.mapping() != RtGenericMapping.NONE,
                    "catalog leaked a mapping hole");
        }
        for (RtSemanticDomain domain : RtSemanticDomain.values()) {
            check(domainCounts[domain.ordinal()] > 0, "required semantic domain is empty: " + domain);
        }
    }

    private static void expectedMappingsAndInputBlockersAreHonest() {
        RtSemanticGateReport report = RtSemanticGate.auditedBaseScene();
        supported(report, RtSemanticFeature.BLOCK_STATE_IDENTITY, RtGenericMapping.CPU_SECTION_MESH);
        supported(report, RtSemanticFeature.FLUID_FLOW_VECTOR_UV,
                RtGenericMapping.CPU_SECTION_MESH);
        supported(report, RtSemanticFeature.MATERIAL_CUTOUT_ALPHA, RtGenericMapping.MATERIAL_ONLY);
        supported(report, RtSemanticFeature.LIGHT_SECTION_BLOCK_SKY,
                RtGenericMapping.MESH_VERTEX_SHADING);
        supported(report, RtSemanticFeature.ENTITY_PACKED_LIGHT,
                RtGenericMapping.INSTANCE_PACKED_LIGHT);
        blocked(report, RtSemanticFeature.ENTITY_DIRECTIONAL_LIGHTING,
                RtSemanticBlockReason.INPUT_ENTITY_RENDER_STATE,
                RtGenericMapping.INSTANCE_DIRECTIONAL_LIGHTING);
        supported(report, RtSemanticFeature.BLOCK_ENTITY_COMMON_STATE,
                RtGenericMapping.MESH_INSTANCE);

        blocked(report, RtSemanticFeature.FLUID_CAMERA_MEDIUM,
                RtSemanticBlockReason.INPUT_FRAME_ENVIRONMENT,
                RtGenericMapping.CAMERA_MEDIUM);
        supported(report, RtSemanticFeature.BLOCK_AMBIENT_OCCLUSION,
                RtGenericMapping.MESH_VERTEX_SHADING);
        blocked(report, RtSemanticFeature.ANIMATION_BLOCK_SPRITE,
                RtSemanticBlockReason.INPUT_ANIMATION_CLOCK,
                RtGenericMapping.TEXTURE_MATERIAL);
        blocked(report, RtSemanticFeature.ANIMATION_FLUID_SPRITE,
                RtSemanticBlockReason.INPUT_ANIMATION_CLOCK,
                RtGenericMapping.TEXTURE_MATERIAL);
        blocked(report, RtSemanticFeature.ANIMATION_ENTITY_POSE,
                RtSemanticBlockReason.INPUT_ENTITY_RENDER_STATE,
                RtGenericMapping.CPU_DEFORMED_MESH_INSTANCE);
        blocked(report, RtSemanticFeature.BLOCK_ENTITY_RENDERER_STATE,
                RtSemanticBlockReason.INPUT_BLOCK_ENTITY_RENDER_STATE,
                RtGenericMapping.CPU_DEFORMED_MESH_INSTANCE);
        blocked(report, RtSemanticFeature.TRANSIENT_BLOCK_BREAKING,
                RtSemanticBlockReason.INPUT_TRANSIENT_RENDER_STATE,
                RtGenericMapping.FRAME_PRIMITIVE_BATCH);
        blocked(report, RtSemanticFeature.TRANSIENT_MOVING_BLOCK,
                RtSemanticBlockReason.INPUT_TRANSIENT_RENDER_STATE,
                RtGenericMapping.FRAME_PRIMITIVE_BATCH);
        blocked(report, RtSemanticFeature.ENTITY_NAME_TAG,
                RtSemanticBlockReason.INPUT_TRANSIENT_RENDER_STATE,
                RtGenericMapping.POST_RT_PRESENTATION);
        blocked(report, RtSemanticFeature.ENVIRONMENT_DISTANCE_FOG,
                RtSemanticBlockReason.INPUT_FRAME_ENVIRONMENT,
                RtGenericMapping.FRAME_FOG);

        check(report.blockedByApiCount() == 0 && report.blockedByOwnerCount() == 0,
                "1.0.2 still exposed an API blocker after directional diffuse publication");
        check(report.blockedByInputCount() == report.blockedCount(),
                "current G5 input blockers were not fully attributed");
    }

    private static void correctnessCapabilityLossFailsClosed() {
        RtSemanticGateReport baseline = RtSemanticGate.auditedBaseScene();
        for (RtRendererCapability capability : RtRendererCapability.values()) {
            if (!capability.correctnessCapability() || !baseline.capabilityMatrix().supports(capability)) {
                continue;
            }
            RtSemanticGateReport degraded = RtSemanticGate.evaluate(
                    RtRendererCapabilityMatrix.audited102().without(capability));
            check(degraded.scopePassed(), "capability loss broke classification completeness");
            check(degraded.blockedByApiCount() > baseline.blockedByApiCount(),
                    "capability loss did not create an API blocker: " + capability);
            check(degraded.blockedReasonCount(capability.missingReason()) > 0,
                    "capability loss was attributed to the wrong reason: " + capability);
            check(degraded.fingerprint() != baseline.fingerprint(),
                    "capability loss did not change the diagnostic fingerprint");
        }
    }

    private static void snapshotCapabilityLossAndCompletionAreMechanical() {
        RtRendererCapabilityMatrix renderer = RtRendererCapabilityMatrix.audited102();
        RtSnapshotCapabilityMatrix baseScene = RtSnapshotCapabilityMatrix.baseScene();
        for (RtSnapshotCapability capability : RtSnapshotCapability.values()) {
            RtSemanticGateReport baseline = RtSemanticGate.evaluate(renderer, baseScene);
            if (baseScene.supports(capability)) {
                RtSemanticGateReport degraded = RtSemanticGate.evaluate(
                        renderer, baseScene.without(capability));
                check(degraded.blockedCount() > baseline.blockedCount(),
                        "removing a G5 input did not block a dependent feature: " + capability);
                check(degraded.blockedByInputCount() > baseline.blockedByInputCount(),
                        "G5 input loss was not attributed to input ownership: " + capability);
            } else {
                RtSemanticGateReport completed = RtSemanticGate.evaluate(
                        renderer, baseScene.with(capability));
                check(completed.blockedCount() < baseline.blockedCount(),
                        "adding a missing snapshot input did not unblock any feature: " + capability);
                check(completed.blockedByApiCount() == baseline.blockedByApiCount(),
                        "snapshot completion changed an independent API blocker: " + capability);
            }
        }
    }

    private static void captureFirstG6OwnersPromoteInputsWithoutHidingPerformanceDebt() {
        RtSemanticGateReport baseScene = RtSemanticGate.auditedBaseScene();
        RtSemanticGateReport g6 = RtSemanticGate.auditedCaptureFirstG6();
        check(baseScene.blockedCount() > 0, "incomplete base-scene input blockers disappeared");
        check(g6.scopePassed() && g6.blockedCount() == 0
                        && g6.supportedCount() == g6.featureCount()
                        && g6.blockedByInputCount() == 0
                        && g6.blockedByApiCount() == 0,
                "capture-first G6 owners left correctness blockers with RTRendererAPI 1.0.2");
        check(g6.snapshotCapabilityMatrix().equals(RtSnapshotCapabilityMatrix.captureFirstG6()),
                "capture-first G6 semantic report used the wrong input surface");
        check(g6.debtFeatureCount() > 0 && g6.debtOccurrenceCount() > 0
                        && !g6.replacementReady(),
                "semantic promotion incorrectly erased remaining performance debt");

        for (RtSnapshotCapability capability : RtSnapshotCapability.values()) {
            check(g6.snapshotCapabilityMatrix().supports(capability),
                    "capture-first G6 input owner missing from the promoted matrix: " + capability);
        }
    }

    private static void baselineMismatchFailsClosed() {
        RtRendererCapabilityMatrix mismatch = RtRendererPublicApiProbe.probe("0.5.1");
        check(mismatch.probeStatus() == RtRendererCapabilityMatrix.ProbeStatus.BASELINE_MISMATCH,
                "unreviewed API version was accepted");
        RtSemanticGateReport report = RtSemanticGate.evaluate(mismatch);
        check(report.classificationComplete() && report.gateFailed() && !report.scopePassed()
                        && report.supportedCount() == 0,
                "unreviewed API baseline escaped as a passing scope");
        check(report.blockedByApiCount() == report.featureCount()
                        && report.blockedReasonCount(RtSemanticBlockReason.API_BASELINE_MISMATCH)
                        == report.featureCount(),
                "baseline mismatch was not applied to every feature");

        RtSemanticGateReport contractFailure = RtSemanticGate.evaluate(
                RtRendererCapabilityMatrix.unavailable(
                        "0.5.1", RtRendererCapabilityMatrix.ProbeStatus.CONTRACT_FAILURE));
        check(contractFailure.classificationComplete() && contractFailure.gateFailed()
                        && contractFailure.blockedReasonCount(
                        RtSemanticBlockReason.API_PUBLIC_CONTRACT_PROBE_FAILED)
                        == contractFailure.featureCount(),
                "public API probe failure escaped as a passing scope");
    }

    private static void missingDuplicateAndUnknownAreGateFailures() {
        RtRendererCapabilityMatrix matrix = RtRendererCapabilityMatrix.audited102();
        RtSemanticClassification[] complete = RtSemanticGate.auditedBaseScene().classifications();

        RtSemanticClassification[] missing = Arrays.copyOf(complete, complete.length - 1);
        RtSemanticGateReport missingReport = RtSemanticGate.audit(
                matrix, RtSnapshotCapabilityMatrix.baseScene(), missing);
        check(missingReport.gateFailed() && missingReport.missingCount() == 1,
                "missing classification was not rejected");

        RtSemanticClassification[] duplicate = Arrays.copyOf(complete, complete.length + 1);
        duplicate[complete.length] = complete[0];
        RtSemanticGateReport duplicateReport = RtSemanticGate.audit(
                matrix, RtSnapshotCapabilityMatrix.baseScene(), duplicate);
        check(duplicateReport.gateFailed() && duplicateReport.duplicateCount() == 1,
                "duplicate classification was not rejected");

        RtSemanticClassification[] unknown = complete.clone();
        unknown[0] = RtSemanticClassification.unknown(complete[0].feature());
        RtSemanticGateReport unknownReport = RtSemanticGate.audit(
                matrix, RtSnapshotCapabilityMatrix.baseScene(), unknown);
        check(unknownReport.gateFailed() && unknownReport.unknownCount() == 1,
                "UNKNOWN classification was not rejected");
    }

    private static void blockedFeaturesCannotReachTheLaterCompiler() {
        RtSemanticGateReport report = RtSemanticGate.auditedBaseScene();
        check(report.requireSupported(RtSemanticFeature.ENTITY_PACKED_LIGHT).feature()
                        == RtSemanticFeature.ENTITY_PACKED_LIGHT,
                "supported feature was rejected");
        try {
            report.requireSupported(RtSemanticFeature.ANIMATION_ENTITY_POSE);
            throw new AssertionError("blocked feature escaped the G7 consumer guard");
        } catch (RtSemanticBlockedException expected) {
            check(expected.feature() == RtSemanticFeature.ANIMATION_ENTITY_POSE
                            && expected.reason() == RtSemanticBlockReason.INPUT_ENTITY_RENDER_STATE,
                    "consumer guard lost structured blocker evidence");
        }
    }

    private static void malformedClassificationRowsAreRejected() {
        expectIllegalArgument(() -> new RtSemanticClassification(
                RtSemanticFeature.BLOCK_STATE_IDENTITY,
                RtSemanticVerdict.SUPPORTED,
                RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                RtSemanticBlockReason.INPUT_SECTION_SNAPSHOT,
                0L, 0L, 0L),
                "SUPPORTED row accepted a blocker");
        expectIllegalArgument(() -> new RtSemanticClassification(
                RtSemanticFeature.BLOCK_STATE_IDENTITY,
                RtSemanticVerdict.BLOCKED,
                RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                RtSemanticBlockReason.NONE,
                0L, 0L, 0L),
                "BLOCKED row accepted no reason");
        expectIllegalArgument(() -> new RtSemanticClassification(
                RtSemanticFeature.BLOCK_STATE_IDENTITY,
                RtSemanticVerdict.SUPPORTED,
                RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                RtSemanticBlockReason.NONE,
                Long.MIN_VALUE, 0L, 0L),
                "classification accepted an unknown capability bit");
    }

    private static void expectIllegalArgument(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalArgumentException expected) {
            // Expected fail-closed contract.
        }
    }

    private static void reportOwnsItsClassificationTable() {
        RtSemanticGateReport report = RtSemanticGate.auditedBaseScene();
        RtSemanticClassification[] copy = report.classifications();
        copy[0] = null;
        check(report.classification(RtSemanticFeature.values()[0]) != null,
                "report leaked a writable classification alias");
    }

    private static void performanceDebtDoesNotMasqueradeAsCorrectnessFailure() {
        RtSemanticGateReport report = RtSemanticGate.auditedBaseScene();
        RtSemanticClassification shading = report.classification(
                RtSemanticFeature.LIGHT_SECTION_BLOCK_SKY);
        check(shading.verdict() == RtSemanticVerdict.SUPPORTED,
                "coarse but exact shading mapping was rejected as incorrect");
        check(shading.hasDebt(RtPerformanceDebt.PROVIDER_SCENE_APPLY_UNMEASURED)
                        && shading.hasDebt(RtPerformanceDebt.PROVIDER_MESH_UPDATE_UNMEASURED)
                        && shading.hasDebt(RtPerformanceDebt.NO_GENERIC_INSTANCE_PAYLOAD),
                "shading path hid unmeasured Provider or custom-payload debt");

        RtSemanticClassification packedLight = report.classification(
                RtSemanticFeature.ENTITY_PACKED_LIGHT);
        check(packedLight.hasDebt(RtPerformanceDebt.PROVIDER_SCENE_APPLY_UNMEASURED),
                "packed-light path hid unmeasured Provider apply cost");
        check(!packedLight.hasDebt(RtPerformanceDebt.PROVIDER_MESH_UPDATE_UNMEASURED)
                        && !packedLight.hasDebt(RtPerformanceDebt.PROVIDER_ACCELERATION_UPDATE_UNMEASURED)
                        && !packedLight.hasDebt(RtPerformanceDebt.TRANSFORM_REQUIRES_TLAS_UPDATE),
                "packed-light narrow path was incorrectly charged mesh/TLAS work");

        RtSemanticClassification transform = report.classification(RtSemanticFeature.ENTITY_TRANSFORM);
        check(transform.hasDebt(RtPerformanceDebt.TRANSFORM_REQUIRES_TLAS_UPDATE)
                        && transform.hasDebt(RtPerformanceDebt.PROVIDER_SCENE_APPLY_UNMEASURED)
                        && transform.hasDebt(RtPerformanceDebt.PROVIDER_ACCELERATION_UPDATE_UNMEASURED),
                "transform path hid TLAS or unmeasured Provider debt");
        RtSemanticClassification animation = report.classification(
                RtSemanticFeature.ANIMATION_BLOCK_SPRITE);
        check(animation.hasDebt(RtPerformanceDebt.FULL_TEXTURE_GENERATION_UPLOAD)
                        && animation.hasDebt(RtPerformanceDebt.NO_SPRITE_ANIMATION_INDIRECTION),
                "sprite fallback hid full-texture/indirection debt");
    }

    private static void supported(
            RtSemanticGateReport report,
            RtSemanticFeature feature,
            RtGenericMapping mapping
    ) {
        RtSemanticClassification classification = report.classification(feature);
        check(classification.verdict() == RtSemanticVerdict.SUPPORTED
                        && classification.mapping() == mapping
                        && classification.blockReason() == RtSemanticBlockReason.NONE,
                "unexpected supported mapping for " + feature + ": " + classification);
    }

    private static void blocked(
            RtSemanticGateReport report,
            RtSemanticFeature feature,
            RtSemanticBlockReason reason,
            RtGenericMapping mapping
    ) {
        RtSemanticClassification classification = report.classification(feature);
        check(classification.verdict() == RtSemanticVerdict.BLOCKED
                        && classification.blockReason() == reason
                        && classification.mapping() == mapping,
                "unexpected blocked mapping for " + feature + ": " + classification);
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
