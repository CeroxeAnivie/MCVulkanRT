package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;

/** Entity-owned slot: no per-frame map, wrapper allocation, or reference to an unloaded entity. */
public interface EntityLightState {
    boolean mcvulkanrt$needsLightState();
    void mcvulkanrt$requestLightState();
    void mcvulkanrt$lightState(Object renderer, long frame, float partial, LivingEntityRenderState state);
    LivingEntityRenderState mcvulkanrt$lightState(Object renderer, long frame, float partial);
    void mcvulkanrt$clearLightState();
}
