package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;

/** Locks the frame-end transaction order without starting Minecraft or Vulkan. */
public final class MinecraftFrameEndOwnerSelfTest {
    private MinecraftFrameEndOwnerSelfTest() {
    }

    public static void main(String[] args) {
        bootstrapSkipsResidentDrainButPublishesAfterAllOtherFlushes();
        steadyStateDrainsResidentWorkBeforeRendererPublication();
        invalidFrameSequenceDoesNotAdvanceMutationProbe();
        System.out.println("MinecraftFrameEndOwnerSelfTest passed");
    }

    private static void bootstrapSkipsResidentDrainButPublishesAfterAllOtherFlushes() {
        List<String> calls = new ArrayList<>();
        MinecraftFrameEndOwner owner = owner(true, 17L, calls);
        owner.execute();
        require(calls.equals(List.of(
                        "compiled:true", "foreground:true", "section", "publication", "frameEnd", "mutation:17"
                )),
                "bootstrap frame-end must flush all admitted facts before one renderer publication");
    }

    private static void steadyStateDrainsResidentWorkBeforeRendererPublication() {
        List<String> calls = new ArrayList<>();
        MinecraftFrameEndOwner owner = owner(false, 31L, calls);
        owner.execute();
        require(calls.equals(List.of(
                        "compiled:false", "foreground:false", "resident:false", "section",
                        "publication", "frameEnd", "mutation:31"
                )),
                "steady-state frame-end must include bounded resident work before publication");
    }

    private static void invalidFrameSequenceDoesNotAdvanceMutationProbe() {
        List<String> calls = new ArrayList<>();
        MinecraftFrameEndOwner owner = owner(false, -1L, calls);
        owner.execute();
        require(!calls.contains("mutation:-1"),
                "a missing accepted renderer frame must not retire an interactive mutation");
    }

    private static MinecraftFrameEndOwner owner(boolean bootstrap, long sequence, List<String> calls) {
        return new MinecraftFrameEndOwner(
                () -> bootstrap,
                value -> calls.add("compiled:" + value),
                value -> calls.add("foreground:" + value),
                value -> calls.add("resident:" + value),
                () -> calls.add("section"),
                () -> calls.add("publication"),
                () -> calls.add("frameEnd"),
                () -> sequence,
                value -> calls.add("mutation:" + value)
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
