package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** Adversarial G11 two-phase resource reload and rollback ownership gate. */
public final class RtAssetResourceReloadSelfTest {
    private RtAssetResourceReloadSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        RtAssetResourceCatalog.abortReload();
        long initialGeneration = RtAssetResourceCatalog.current().generation();

        long firstToken = RtAssetResourceCatalog.beginReload();
        RtAssetResourceGeneration first = RtAssetTestResources.cube(101L, false, false);
        RtAssetResourceCatalog.stagePrepared(firstToken, first);
        check(RtAssetResourceCatalog.current().generation() == initialGeneration,
                "prepare exposed a mixed resource generation");
        RtAssetResourceCatalog.ReloadCommit firstCommit = RtAssetResourceCatalog.sealReload();
        check(firstCommit.reloadToken() == firstToken
                        && firstCommit.resourceGeneration() == first.generation()
                        && RtAssetResourceCatalog.current().generation() == initialGeneration,
                "whole-reload success bypassed the G2 activation boundary");
        check(RtAssetResourceCatalog.activatePrepared(
                        firstCommit.reloadToken(), firstCommit.resourceGeneration()),
                "matching prepared generation was not activated");
        check(RtAssetResourceCatalog.current() == first,
                "activation did not publish the exact immutable candidate");
        check(first.fluidStateCount() > 0,
                "immutable resource generation lost its fluid-state table");
        for (int fluidStateId = 0; fluidStateId < first.fluidStateCount(); fluidStateId++) {
            RtResolvedFluidModel fluid = first.fluidModel(fluidStateId);
            check(fluid != null && fluid.stillMaterialId() == fluid.flowingMaterialId(),
                    "immutable resource generation lost a resolved fluid material closure");
        }

        long rollbackToken = RtAssetResourceCatalog.beginReload();
        RtAssetResourceGeneration rolledBack = RtAssetTestResources.cube(102L, false, false);
        RtAssetResourceCatalog.stagePrepared(rollbackToken, rolledBack);
        RtAssetResourceCatalog.abortReload();
        check(RtAssetResourceCatalog.current() == first
                        && !RtAssetResourceCatalog.reloadPending(),
                "failed reload replaced the active generation");

        long pendingToken = RtAssetResourceCatalog.beginReload();
        expectIllegalState(RtAssetResourceCatalog::beginReload,
                "overlapping reload was admitted");
        RtAssetResourceCatalog.abortReload();
        check(pendingToken > firstToken, "reload tokens were not monotonic");

        RtAssetResourceCatalogSnapshot snapshot = RtAssetResourceCatalog.snapshot();
        check(snapshot.activeGeneration() == first.generation()
                        && snapshot.reloadsActivated() == 1L
                        && snapshot.reloadsAborted() >= 2L
                        && snapshot.reloadFailures() == 1L
                        && snapshot.gateFailed(),
                "reload diagnostics lost activation, rollback, or fault evidence: " + snapshot);
        System.out.printf(
                "G11_RESOURCE_RELOAD_PASS active=%d started=%d prepared=%d sealed=%d "
                        + "activated=%d aborted=%d injectedFailures=%d%n",
                snapshot.activeGeneration(), snapshot.reloadsStarted(),
                snapshot.reloadsPrepared(), snapshot.reloadsSealed(),
                snapshot.reloadsActivated(), snapshot.reloadsAborted(),
                snapshot.reloadFailures()
        );
    }

    private static void expectIllegalState(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalStateException expected) {
            // Expected fail-closed path.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
