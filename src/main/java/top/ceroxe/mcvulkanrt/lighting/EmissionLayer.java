package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;

/** Authored self-lit layer data, sampled without submitting or drawing another entity. */
public interface EmissionLayer {
    record Emission(float level, int rgb,float power) {
        public Emission(float level,int rgb) { this(level,rgb,1); }
        public static final Emission NONE = new Emission(0, 0xffffff);
        public static Emission alpha(float alpha, int rgb) {
            return new Emission(15,rgb,Math.clamp(alpha,0f,1f));
        }
    }
    Emission mcvulkanrt$emission(LivingEntityRenderState state);
}
