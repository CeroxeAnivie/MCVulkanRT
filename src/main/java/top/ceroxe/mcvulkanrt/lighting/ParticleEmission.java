package top.ceroxe.mcvulkanrt.lighting;

/** Converts the native smooth lightmap byte to the renderer's 0..15 block-light domain. */
public final class ParticleEmission {
    private ParticleEmission() {}

    public static float blockLevel(int lightCoords) {
        // Most particles use 0..240, but FireflyParticle legitimately reaches 255.
        // Saturate the byte, not its low nibble: wrapping 240..255 would make a bright
        // source suddenly go dark. Sky light must never become local emission.
        return Math.min(lightCoords & 0xff, 240) / 16f;
    }
}
