package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.TextureAsset;

/** Single-writer, allocation-free handoff into the bounded scene texture-update queue. */
@FunctionalInterface
public interface RtAnimationTextureSink {
    boolean offer(long resourceGeneration, TextureAsset texture);
}
