package top.ceroxe.mcvulkanrt.bridge;

import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Verifies one coherent source plan, dirty publication and frame claim transaction. */
public final class MinecraftSourceRequestOwnerSelfTest {
    private MinecraftSourceRequestOwnerSelfTest() {
    }

    public static void main(String[] args) {
        publishesExactlyThePlannedTicketOncePerFrame();
        keepsMutationProgressIndependentFromCpuBackpressure();
        System.out.println("MinecraftSourceRequestOwnerSelfTest passed");
    }

    private static void publishesExactlyThePlannedTicketOncePerFrame() {
        MinecraftSourceAdmissionOwner<String> admission =
                new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
        SectionKey nearest = new SectionKey(0, 4, 0);
        SectionKey farther = new SectionKey(3, 4, 0);
        PackedSectionMembership target = PackedSectionMembership.canonicalDistinct(List.of(nearest, farther));
        MinecraftSourceRequestOwner<String> owner = new MinecraftSourceRequestOwner<>(
                admission, ignored -> Set.of(nearest, farther),
                LoggerFactory.getLogger(MinecraftSourceRequestOwnerSelfTest.class)
        );
        List<SectionKey> dirtied = new ArrayList<>();
        RendererFrameState frame = frameStateAt(17L, 0.0, 64.0, 0.0);

        MinecraftSourceRequestOwner.RequestResult first = owner.request(
                target, frame, emptyBacklog(), dirtied::add
        );
        MinecraftSourceRequestOwner.RequestResult duplicate = owner.request(
                target, frame, emptyBacklog(), dirtied::add
        );
        require(!first.duplicateFrame() && duplicate.duplicateFrame()
                        && Set.copyOf(dirtied).equals(first.plan().ticket())
                        && dirtied.size() == first.plan().ticket().size(),
                "one frame claim must dirty exactly one immutable plan and never replay it");
        require(dirtied.getFirst().equals(nearest),
                "source request transaction must preserve camera-priority ordering at the dirty boundary");
    }

    private static void keepsMutationProgressIndependentFromCpuBackpressure() {
        MinecraftSourceAdmissionOwner<String> admission =
                new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
        SectionKey mutation = new SectionKey(20, 4, 20);
        admission.pendingRefreshes().enqueue(
                mutation, "edit", mutation.y(), SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        MinecraftSourceRequestOwner<String> owner = new MinecraftSourceRequestOwner<>(
                admission, ignored -> Set.of(),
                LoggerFactory.getLogger(MinecraftSourceRequestOwnerSelfTest.class)
        );
        List<SectionKey> dirtied = new ArrayList<>();
        MinecraftSourceRequestOwner.RequestResult result = owner.request(
                PackedSectionMembership.empty(),
                frameStateAt(18L, 0.0, 64.0, 0.0),
                saturatedBacklog(),
                dirtied::add
        );
        require(result.plan().mutationSelections().equals(List.of(mutation))
                        && dirtied.equals(List.of(mutation)),
                "CPU source backpressure must not suppress the dedicated interactive mutation request");
    }

    private static RendererFrameState frameStateAt(long sequence, double x, double y, double z) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                x,
                y,
                z,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                true
        );
    }

    private static RendererUpdateLoop.BacklogSnapshot emptyBacklog() {
        return RendererUpdateLoop.BacklogSnapshot.empty();
    }

    private static RendererUpdateLoop.BacklogSnapshot saturatedBacklog() {
        return new RendererUpdateLoop.BacklogSnapshot(64, 0, 64, 64, 16, 16, 16, 64, 64);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
