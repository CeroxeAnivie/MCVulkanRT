package top.ceroxe.mcvulkanrt.bridge;

/** Verifies that the public mixin contract cannot drift from its internal transaction result. */
public final class RenderObservationFacadeContractSelfTest {
    private RenderObservationFacadeContractSelfTest() {
    }

    public static void main(String[] args) {
        sourceAdmissionContractMatchesRuntime();
        worldPassContractMatchesRuntime();
        System.out.println("RenderObservationFacadeContractSelfTest passed");
    }

    private static void sourceAdmissionContractMatchesRuntime() {
        for (RenderObservationRuntime.ImmutableSourceAdmission internal
                : RenderObservationRuntime.ImmutableSourceAdmission.values()) {
            RenderObservationHooks.ImmutableSourceAdmission external =
                    RenderObservationHooks.ImmutableSourceAdmission.valueOf(internal.name());
            require(external.retryRequired() == internal.retryRequired(),
                    "source admission retry contract drifted for " + internal);
        }
    }

    private static void worldPassContractMatchesRuntime() {
        for (RenderObservationRuntime.WorldPassDecision internal
                : RenderObservationRuntime.WorldPassDecision.values()) {
            RenderObservationHooks.WorldPassDecision external =
                    RenderObservationHooks.WorldPassDecision.valueOf(internal.name());
            require(external.rtOwned() == internal.rtOwned()
                            && external.prepareFeatures() == internal.prepareFeatures()
                            && external.compileSections() == internal.compileSections()
                            && external.uploadTerrain() == internal.uploadTerrain()
                            && external.updateOcclusion() == internal.updateOcclusion(),
                    "world-pass contract drifted for " + internal);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
