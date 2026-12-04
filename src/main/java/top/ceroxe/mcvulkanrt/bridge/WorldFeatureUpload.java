package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.SubmitNodeStorage;

/** Render-thread rendezvous after the world's last CPU vertex and before its shared GPU upload. */
public interface WorldFeatureUpload {
    void mcvulkanrt$beforeUpload(SubmitNodeStorage nodes, Runnable ready);

    interface Vertices {
        void mcvulkanrt$finishVertices();
        void mcvulkanrt$sortWorldTranslucency(boolean enabled);
    }
}
