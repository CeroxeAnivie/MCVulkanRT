package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

/** Adversarial identity and fallback checks for immutable extraction targets. */
public final class MinecraftExtractionTargetOwnerSelfTest {
    private MinecraftExtractionTargetOwnerSelfTest() {
    }

    public static void main(String[] args) {
        nativePreparationSupersedesBootstrapFrustumWithoutMergingIt();
        equalCoverageReusesEffectiveIdentity();
        resetRemovesBothTargetGenerations();
        System.out.println("MinecraftExtractionTargetOwnerSelfTest passed");
    }

    private static void nativePreparationSupersedesBootstrapFrustumWithoutMergingIt() {
        MinecraftExtractionTargetOwner owner = new MinecraftExtractionTargetOwner();
        SectionKey visible = new SectionKey(1, 4, 1);
        SectionKey successor = new SectionKey(8, 4, 1);
        ExtractionTarget visibleTarget = ExtractionTarget.from(Set.of(visible));
        owner.refreshEffectiveTarget(visibleTarget);
        require(owner.effectiveTarget() == visibleTarget,
                "bootstrap must use the published raster target by identity");

        MinecraftExtractionTargetOwner.Update update = owner.replaceSourcePreparation(
                Set.of(successor),
                visibleTarget
        );
        require(update.coverageChanged() && update.previousKeys().isEmpty(),
                "the first native successor must transition from empty preparation, not reinterpret bootstrap visibility as work");
        require(owner.effectiveTarget().keys().equals(Set.of(successor)),
                "native successor must replace, not merge with, the moving raster frustum");
    }

    private static void equalCoverageReusesEffectiveIdentity() {
        MinecraftExtractionTargetOwner owner = new MinecraftExtractionTargetOwner();
        SectionKey key = new SectionKey(2, 5, -3);
        ExtractionTarget visible = ExtractionTarget.from(Set.of(key));
        owner.replaceSourcePreparation(Set.of(key), visible);
        ExtractionTarget first = owner.effectiveTarget();
        owner.replaceSourcePreparation(Set.copyOf(List.of(key)), visible);
        require(owner.effectiveTarget() == first,
                "equal successor coverage must not create a false worker-generation transition");
    }

    private static void resetRemovesBothTargetGenerations() {
        MinecraftExtractionTargetOwner owner = new MinecraftExtractionTargetOwner();
        owner.replaceSourcePreparation(Set.of(new SectionKey(3, 6, 2)), ExtractionTarget.empty());
        owner.reset();
        require(owner.effectiveTarget().keys().isEmpty(), "world reset must remove effective ticket");
        require(owner.replaceSourcePreparation(Set.of(), ExtractionTarget.empty()).nextKeys().isEmpty(),
                "world reset must remove retained native preparation coverage");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
