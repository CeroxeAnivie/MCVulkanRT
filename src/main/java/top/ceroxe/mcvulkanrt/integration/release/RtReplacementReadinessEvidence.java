package top.ceroxe.mcvulkanrt.integration.release;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilationPipelineSnapshot;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRegistrySnapshot;
import top.ceroxe.mcvulkanrt.integration.authority.RtSectionResidencySnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtProviderStatus;

/** Primitive G0-G11 evidence consumed by the low-frequency G12 cutover gate. */
public record RtReplacementReadinessEvidence(
        long levelEpoch,
        boolean levelActive,
        long acceptedSceneRevision,
        boolean resourceGenerationReady,
        boolean cameraReady,
        int staticPipelineDebt,
        int residencyDebt,
        boolean semanticBlocked,
        boolean upstreamFailed,
        boolean cameraRegionReady,
        boolean providerReady,
        boolean providerFailed
) {
    public RtReplacementReadinessEvidence(
            long levelEpoch,
            boolean levelActive,
            long acceptedSceneRevision,
            boolean resourceGenerationReady,
            boolean cameraReady,
            int staticPipelineDebt,
            int residencyDebt,
            boolean semanticBlocked,
            boolean upstreamFailed
    ) {
        this(levelEpoch, levelActive, acceptedSceneRevision, resourceGenerationReady, cameraReady,
                staticPipelineDebt, residencyDebt, semanticBlocked, upstreamFailed, cameraReady,
                true, false);
    }

    /** Compatibility constructor for pre-provider-readiness evidence producers. */
    public RtReplacementReadinessEvidence(
            long levelEpoch,
            boolean levelActive,
            long acceptedSceneRevision,
            boolean resourceGenerationReady,
            boolean cameraReady,
            int staticPipelineDebt,
            int residencyDebt,
            boolean semanticBlocked,
            boolean upstreamFailed,
            boolean cameraRegionReady
    ) {
        this(levelEpoch, levelActive, acceptedSceneRevision, resourceGenerationReady, cameraReady,
                staticPipelineDebt, residencyDebt, semanticBlocked, upstreamFailed,
                cameraRegionReady, true, false);
    }

    public RtReplacementReadinessEvidence {
        if (levelEpoch < 0L || acceptedSceneRevision < -1L
                || staticPipelineDebt < 0 || residencyDebt < 0) {
            throw new IllegalArgumentException("replacement readiness evidence is out of range");
        }
        if (providerReady && providerFailed) {
            throw new IllegalArgumentException("Provider cannot be READY and FAILED simultaneously");
        }
    }

    public static RtReplacementReadinessEvidence from(
            RtAuthorityRegistrySnapshot registry,
            RtAssetCompilationPipelineSnapshot pipeline,
            boolean semanticBlocked,
            boolean upstreamFailed
    ) {
        if (registry == null || pipeline == null || pipeline.compiler() == null
                || pipeline.residency() == null || pipeline.scene() == null) return null;
        RtAssetCompilerSnapshot compiler = pipeline.compiler();
        RtSectionResidencySnapshot residency = pipeline.residency();
        RtSceneGateSnapshot scene = pipeline.scene();

        int staticDebt = 0;
        staticDebt = add(staticDebt, pipeline.deferredSectionDebt());
        staticDebt = add(staticDebt, pipeline.awaitingAuthorityDebt());
        staticDebt = add(staticDebt, pipeline.blockedSectionDebt());
        staticDebt = add(staticDebt, compiler.pending());
        staticDebt = add(staticDebt, compiler.building());
        staticDebt = add(staticDebt, compiler.completed());
        staticDebt = add(staticDebt, compiler.activeResultLeases());
        staticDebt = add(staticDebt, scene.pendingResults());
        staticDebt = add(staticDebt, scene.openResultLeases());
        staticDebt = add(staticDebt, scene.pendingRetirements());
        if (compiler.reservedResultBytes() != 0L || scene.resetPending()) {
            staticDebt = add(staticDebt, 1);
        }
        int residencyDebt = add(residency.pendingEvictions(), residency.heldCandidateDebt());
        boolean resourceReady = scene.acceptedResourceGeneration() > 0L
                && scene.acceptedResourceGeneration()
                == scene.acceptedSectionResourceClosureGeneration();
        boolean cameraRegionReady = residency.cameraRegionReady();
        boolean providerFailed = scene.observedLifecycleState() == RtLifecycleState.FAILED
                || scene.observedProviderStatus() == RtProviderStatus.FAILED
                || scene.observedLifecycleFailureCode() != top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode.NONE;
        boolean providerNotReady = scene.observedLifecycleState() != RtLifecycleState.READY
                || scene.observedProviderStatus() != RtProviderStatus.READY;
        return new RtReplacementReadinessEvidence(
                registry.levelEpoch(), registry.levelActive(), scene.acceptedSceneRevision(),
                resourceReady, residency.cameraReady() && cameraRegionReady, staticDebt, residencyDebt,
                semanticBlocked, upstreamFailed || registry.gateFailed() || providerFailed
                        || pipeline.gateFailed() || compiler.gateFailed()
                        || residency.gateFailed() || scene.gateFailed(), cameraRegionReady,
                !providerNotReady, providerFailed);
    }

    private static int add(int left, int right) {
        if (right < 0) throw new IllegalArgumentException("readiness debt must not be negative");
        return right > Integer.MAX_VALUE - left ? Integer.MAX_VALUE : left + right;
    }
}
