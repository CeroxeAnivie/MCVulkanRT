package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeStorage;

import java.util.List;

/** Locks ownership transfer for vanilla CPU submissions at RT takeover. */
public final class VanillaFeatureSubmissionBoundarySelfTest {
    private VanillaFeatureSubmissionBoundarySelfTest() {
    }

    public static void main(String[] args) {
        declinedReplacementPreservesVanillaSubmissions();
        acceptedReplacementReleasesEveryOrderBucket();
        acceptedEmptyStorageRemainsIdempotent();
        System.out.println("VanillaFeatureSubmissionBoundarySelfTest passed");
    }

    private static void declinedReplacementPreservesVanillaSubmissions() {
        SubmitNodeStorage storage = populatedStorage();

        boolean accepted = VanillaFeatureSubmissionBoundary.complete(false, storage);

        require(!accepted, "declined replacement must remain declined");
        require(!storage.getSubmitsPerOrder().isEmpty(),
                "declined replacement must preserve submissions for vanilla prepareFrame");
    }

    private static void acceptedReplacementReleasesEveryOrderBucket() {
        SubmitNodeStorage storage = populatedStorage();

        boolean accepted = VanillaFeatureSubmissionBoundary.complete(true, storage);

        require(accepted, "accepted replacement must remain accepted");
        require(storage.getSubmitsPerOrder().isEmpty(),
                "accepted replacement must not retain submissions across frames");
    }

    private static void acceptedEmptyStorageRemainsIdempotent() {
        SubmitNodeStorage storage = new SubmitNodeStorage();

        require(VanillaFeatureSubmissionBoundary.complete(true, storage),
                "empty accepted replacement must remain accepted");
        require(storage.getSubmitsPerOrder().isEmpty(),
                "empty accepted replacement must remain empty");
    }

    private static SubmitNodeStorage populatedStorage() {
        SubmitNodeStorage storage = new SubmitNodeStorage();
        storage.submitShadow(new PoseStack(), 1.0F, List.of());
        storage.order(7).submitShadow(new PoseStack(), 2.0F, List.of());
        require(storage.getSubmitsPerOrder().size() == 2,
                "test fixture must populate independent order buckets");
        return storage;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
