package top.ceroxe.mcvulkanrt.lighting;

public interface ParticleEmitter {
    void mcvulkanrt$blockSource(BlockParticleSource source);
    default void mcvulkanrt$capture(DynamicLightBuffer target, float partialTick) { mcvulkanrt$capture(target, partialTick, null); }
    void mcvulkanrt$capture(DynamicLightBuffer target, float partialTick, BlockLightIndex.SectionRange range);
}
