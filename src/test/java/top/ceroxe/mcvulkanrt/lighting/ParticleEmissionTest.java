package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.FireflyParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParticleEmissionTest {
    @Test void fireworkFlashStartsBrightAndIsGoneAtTheEndOfItsFourTicks() {
        assertEquals(1f, ParticleEmission.burstPower(0,4,0));
        assertEquals(.3f, ParticleEmission.burstPower(0,4,0,.3f));
        assertEquals(.25f, ParticleEmission.burstPower(2,4,0));
        assertTrue(ParticleEmission.burstPower(2,4,.5f)<ParticleEmission.burstPower(2,4,0));
        assertEquals(0f, ParticleEmission.burstPower(3,4,1));
        assertEquals(0f, ParticleEmission.burstPower(0,0,0));
    }
    @Test void emissiveLayersRetainContinuousIntensityWithoutIntegerStepsOrMinimumFlash() {
        assertEquals(0, EmissionLayer.Emission.alpha(0, 0xffffff).power());
        assertEquals(.001f, EmissionLayer.Emission.alpha(.001f, 0xffffff).power(), .000001);
        assertEquals(.5f, EmissionLayer.Emission.alpha(.5f, 0xffffff).power());
        assertEquals(.501f, EmissionLayer.Emission.alpha(.501f, 0xffffff).power(), .000001);
        assertEquals(1, EmissionLayer.Emission.alpha(2, 0xffffff).power());
        assertEquals(15, EmissionLayer.Emission.alpha(.001f, 0xffffff).level(), "Alpha changes power, not authored reach");
    }
    @Test void particlePowerUsesActualAreaAlphaAndNativeLightWithoutRoomSizedBirthFlashes() {
        assertEquals(0, ParticleEmission.power(240,.1f,1,0,100,0));
        assertEquals(.04f, ParticleEmission.power(240,.1f,1,50,100,0), .000001);
        assertEquals(.01f, ParticleEmission.power(240,.1f,.25f,50,100,0), .000001);
        assertEquals(0, ParticleEmission.power(0xf00000,.5f,1,50,100,0));
        assertEquals(0, ParticleEmission.power(240,.5f,1,100,100,0));
        assertEquals(0, ParticleEmission.power(240,Float.NaN,1,50,100,0));
    }
    @Test void everyNativeByteIsBoundedMonotonicAndIndependentOfSkyLight() {
        var target = new DynamicLightBuffer();
        float previous = -1;
        for (int block = 0; block <= 255; block++) {
            float level = ParticleEmission.blockLevel(block);
            assertTrue(level >= previous && level >= 0 && level <= 15);
            for (int sky = 0; sky <= 255; sky++) {
                assertEquals(level, ParticleEmission.blockLevel(block | sky << 16));
            }
            target.begin();
            target.add(0, 0, 0, level, 0xffffff, .03f);
            previous = level;
        }
        assertEquals(0, ParticleEmission.blockLevel(0xf00000));
        assertEquals(14, ParticleEmission.blockLevel(224));
        assertEquals(15, ParticleEmission.blockLevel(240));
        assertEquals(15, ParticleEmission.blockLevel(255));
    }

    @Test void actualFireflyBrightnessCoversEveryLifetimeAndRetainsItsNativeFade() throws Exception {
        // Its native light method needs only age/lifetime. Construct the real class without
        // a world or sprite; no window, fabricated fade function or modified game lifetime.
        var constructor = FireflyParticle.class.getDeclaredConstructor(ClientLevel.class,
                double.class, double.class, double.class, double.class, double.class, double.class,
                TextureAtlasSprite.class);
        constructor.setAccessible(true);
        var particle = constructor.newInstance(null, 0, 0, 0, 0, 0, 0, null);
        var age = Particle.class.getDeclaredField("age");
        age.setAccessible(true);
        var target = new DynamicLightBuffer();
        boolean sawNative255 = false;
        for (int lifetime = 200; lifetime <= 300; lifetime++) {
            particle.setLifetime(lifetime);
            assertEquals(0, ParticleEmission.blockLevel(particle.getLightCoords(0)));
            for (int tick = 0; tick <= lifetime; tick++) {
                age.setInt(particle, tick);
                for (float partial : new float[]{0, .5f, 1}) {
                    int coords = particle.getLightCoords(partial);
                    sawNative255 |= (coords & 255) == 255;
                    float level = ParticleEmission.blockLevel(coords);
                    target.begin();
                    target.add(0, 0, 0, level, 0xffffff, .03f);
                    assertEquals(level > 0 ? 1 : 0, target.sourceCount());
                }
            }
            assertEquals(0, ParticleEmission.blockLevel(particle.getLightCoords(0)));
            age.setInt(particle, 0);
        }
        assertTrue(sawNative255, "Regression must reach the native value that previously stopped RT");
    }
}
