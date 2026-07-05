package top.ceroxe.mcvulkanrt.renderer.scene;

public record SectionKey(int x, int y, int z) {
    public ChunkKey chunkKey() {
        return new ChunkKey(x, z);
    }
}
