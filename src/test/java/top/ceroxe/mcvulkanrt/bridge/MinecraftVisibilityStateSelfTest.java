package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;

/** Pure immutable-visibility handoff checks; no Minecraft/Vulkan runtime required. */
public final class MinecraftVisibilityStateSelfTest {
    private MinecraftVisibilityStateSelfTest() {
    }

    public static void main(String[] args) {
        MinecraftVisibilityState state = new MinecraftVisibilityState();
        SectionKey first = new SectionKey(2, 3, 4);
        SectionKey second = new SectionKey(5, 3, 4);
        require(state.replaceTarget(ExtractionTarget.from(Set.of(first))).isEmpty(),
                "first publication must have no predecessor");
        require(state.replaceTarget(ExtractionTarget.from(Set.of(second))).equals(Set.of(first)),
                "replacement must return the complete prior target");
        state.publishChunkColumns(Set.of(new ChunkKey(5, 4)));
        require(state.chunkColumns().equals(Set.of(new ChunkKey(5, 4))),
                "chunk columns must publish an immutable current snapshot");
        state.reset();
        require(state.target().keys().isEmpty() && state.chunkColumns().isEmpty(),
                "world reset must not retain a prior frustum");
        System.out.println("MinecraftVisibilityStateSelfTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
