package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.lighting.EntityLightState;

@Mixin(LivingEntity.class)
abstract class EntityLightStateMixin implements EntityLightState {
    @Unique private Object mcvulkanrt$lightRenderer;
    @Unique private LivingEntityRenderState mcvulkanrt$lightState;
    @Unique private long mcvulkanrt$lightFrame;
    @Unique private float mcvulkanrt$lightPartial;
    @Unique private boolean mcvulkanrt$needsLightState;

    @Override public boolean mcvulkanrt$needsLightState() { return mcvulkanrt$needsLightState; }
    @Override public void mcvulkanrt$requestLightState() { mcvulkanrt$needsLightState = true; }

    @Override public void mcvulkanrt$lightState(Object renderer, long frame, float partial, LivingEntityRenderState state) {
        mcvulkanrt$lightRenderer = renderer;
        mcvulkanrt$lightFrame = frame;
        mcvulkanrt$lightPartial = partial;
        mcvulkanrt$lightState = state;
    }

    @Override public LivingEntityRenderState mcvulkanrt$lightState(Object renderer, long frame, float partial) {
        return mcvulkanrt$lightFrame == frame && mcvulkanrt$lightRenderer == renderer
                && Float.compare(mcvulkanrt$lightPartial, partial) == 0 ? mcvulkanrt$lightState : null;
    }

    @Override public void mcvulkanrt$clearLightState() {
        mcvulkanrt$lightRenderer = null;
        mcvulkanrt$lightState = null;
    }
}
