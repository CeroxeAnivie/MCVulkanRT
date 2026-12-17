package top.ceroxe.mcvulkanrt.lighting;

/** Converts the native smooth lightmap byte to the renderer's 0..15 block-light domain. */
public final class ParticleEmission {
    private ParticleEmission() {}

    /** Flash peaks at ignition, then releases its energy over the lifetime of the actual burst. */
    public static float burstPower(int age, int lifetime, float partialTick) {
        return burstPower(age,lifetime,partialTick,1f);
    }
    public static float burstPower(int age, int lifetime, float partialTick,float alpha) {
        if (lifetime <= 0) return 0;
        float remaining = 1 - Math.clamp((age + partialTick) / lifetime, 0f, 1f);
        return remaining * remaining * Math.clamp(alpha,0f,1f);
    }

    /** A full-bright quad is self-lit, not a unit-block lamp. Convert its actual area to power. */
    public static float power(int lightCoords,float halfSize,float alpha,int age,int lifetime,float partialTick) {
        if(!Float.isFinite(halfSize) || halfSize<0 || !Float.isFinite(alpha)) return 0;
        float area=Math.clamp(4f*halfSize*halfSize,0f,1f);
        return area*Math.clamp(alpha,0f,1f)*(blockLevel(lightCoords)/15f)*lifetimeWeight(age,lifetime,partialTick);
    }

    /** A tiny, full-bright speck must not switch a room-sized point light on/off in one tick. */
    public static float lifetimeWeight(int age, int lifetime, float partialTick) {
        if (lifetime <= 0) return 0;
        float time = age + Math.clamp(partialTick,0f,1f);
        float edge = Math.min(2f,lifetime*.25f);
        float t = Math.clamp(Math.min(time, lifetime-time)/edge,0f,1f);
        return t*t*(3f-2f*t);
    }

    public static float blockLevel(int lightCoords) {
        // Most particles use 0..240, but FireflyParticle legitimately reaches 255.
        // Saturate the byte, not its low nibble: wrapping 240..255 would make a bright
        // source suddenly go dark. Sky light must never become local emission.
        return Math.min(lightCoords & 0xff, 240) / 16f;
    }
}
