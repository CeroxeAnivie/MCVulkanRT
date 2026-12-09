package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AtmosphericMediumTest {
    private static FogData fog(float start, float end, float r, float g, float b) {
        var fog = new FogData();
        fog.environmentalStart = start;
        fog.environmentalEnd = end;
        fog.renderDistanceStart = 180;
        fog.renderDistanceEnd = 192;
        fog.color.set(r, g, b, 1);
        return fog;
    }

    @Test void atmosphericDistanceTracksWeatherIndependentlyOfChunkDistance() {
        var dry = fog(0, 1024, .5f, .04f, 1);
        var air = AtmosphericMedium.sample(dry, false);
        var frame = AtmosphericMedium.frameFog(dry, air);
        assertEquals(.5, Math.exp(-512 * frame.exteriorExtinction()), 1e-6);
        assertEquals(.21404114f, frame.exteriorRed(), 1e-6);
        assertEquals(.04f / 12.92f, frame.exteriorGreen(), 1e-7);
        assertEquals(Float.MAX_VALUE, frame.sphericalStart());
        assertEquals(180, frame.cylindricalStart());
        assertEquals(192, frame.cylindricalEnd());
        assertTrue(AtmosphericMedium.sample(fog(-160, 768, 0, 0, 0), false).extinction() > air.extinction());
        assertNull(AtmosphericMedium.sample(fog(0, Float.MAX_VALUE, 0, 0, 0), false));
    }

    @Test void shelterDimsInScatteringNotVisibilityOrUnderwaterExterior() {
        var f=fog(0,512,.62f,.75f,.9f);
        var outside=AtmosphericMedium.sample(f,false,1);var inside=AtmosphericMedium.sample(f,false,0);
        assertEquals(outside.extinction(),inside.extinction());
        assertEquals(.035f,inside.blue()/outside.blue(),1e-6);
        assertEquals(AtmosphericMedium.sample(f,true,1),AtmosphericMedium.sample(f,true,0));
    }

    @Test void submergedCameraKeepsWaterRangeAndUsesOnlyAtmosphereForExterior() {
        var water = fog(-8, 32, .1f, .2f, .9f);
        var outside = AtmosphericMedium.sample(fog(10, 96, .6f, .5f, .3f), true);
        var frame = AtmosphericMedium.frameFog(water, outside);
        assertEquals(.5, Math.exp(-53 * frame.exteriorExtinction()), 1e-6);
        assertEquals(.3185468f, frame.exteriorRed(), 1e-6);
        assertEquals(.01002283f, frame.red(), 1e-6);
        assertEquals(-8, frame.sphericalStart());
        assertEquals(32, frame.sphericalEnd());
    }

    @Test void selectedEnvironmentAndBossOverrideOwnTheirVisibility() {
        assertTrue(AtmosphericMedium.samplesAir(new AtmosphericFogEnvironment(), false));
        assertTrue(AtmosphericMedium.samplesAir(new WaterFogEnvironment(), false));
        assertFalse(AtmosphericMedium.samplesAir(new AtmosphericFogEnvironment(), true));
        assertFalse(AtmosphericMedium.samplesAir(new WaterFogEnvironment(), true));
        for (var special : new FogEnvironment[]{new BlindnessFogEnvironment(), new DarknessFogEnvironment(),
                new PowderedSnowFogEnvironment(), new LavaFogEnvironment()}) assertFalse(AtmosphericMedium.samplesAir(special, false));
        var frame = AtmosphericMedium.frameFog(fog(1, 4, 0, 0, 0), null);
        assertEquals(0, frame.exteriorExtinction());
        assertEquals(4, frame.sphericalEnd());
    }

    @Test void uniformPreservesVanillaPrefixAndClearsAllAirDataWhenDisabled() {
        var bytes = ByteBuffer.allocate(64);
        bytes.putFloat(36, 200);
        var air = new AtmosphericMedium(.125f, .25f, .5f, .75f, true);
        AtmosphericMedium.writeUniform(bytes.position(40), air);
        assertEquals(64, bytes.position());
        assertEquals(200, bytes.getFloat(36));
        assertEquals(.25f, bytes.getFloat(48));
        assertEquals(.75f, bytes.getFloat(56));
        assertEquals(-.125f, bytes.getFloat(60));
        AtmosphericMedium.writeUniform(bytes.position(40), null);
        assertEquals(0, bytes.getLong(48));
        assertEquals(0, bytes.getLong(56));
    }
}
