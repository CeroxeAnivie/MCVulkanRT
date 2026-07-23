package top.ceroxe.mcvulkanrt.minecraft.publication;

import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

/** Narrow renderer boundary; production binds it to RendererSceneObservationPort::onWorldPublication. */
@FunctionalInterface
public interface McRendererWorldPublicationSink {
    void publish(RendererWorldPublication publication);
}
