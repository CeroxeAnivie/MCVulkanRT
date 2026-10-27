package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeLightmapTest {
    @Test void lightmapUsesVanillaAxesTintNightVisionAndDarkness() {
        var state=new LightmapRenderState();state.needsUpdate=true;state.blockFactor=1;state.skyFactor=1;
        state.ambientColor=new Vector3f();state.blockLightTint=new Vector3f(1,0,0);state.skyLightColor=new Vector3f(0,0,1);
        int[] table=NativeLightmap.evaluate(state);
        assertEquals(0xff000000,table[0]);
        assertEquals(0xffff0000,table[15],"Sky axis must carry the blue native sky tint");
        assertEquals(255,table[15*16]&255,"Block axis must retain red block lighting");
        assertEquals(230,(table[15*16]>>>8)&255,1,"Native edge-level tint mixes ninety percent white");
        state.skyFactor=0;state.blockFactor=0;state.nightVisionEffectIntensity=.5f;state.nightVisionColor=new Vector3f(0,1,0);
        assertEquals(0xff008000,NativeLightmap.evaluate(state)[0]);
        state.darknessEffectScale=.5f;state.brightness=1;
        assertEquals(0xff000000,NativeLightmap.evaluate(state)[0],"All-zero native color must not become NaN under brightness correction");
    }
    @Test void unchangedLookupKeepsItsIdentityAndOldSnapshotsStayImmutable() {
        var state=new LightmapRenderState();state.needsUpdate=true;state.ambientColor=new Vector3f(.1f);
        NativeLightmap.capture(state);var old=NativeLightmap.current();int original=old.texelsRgba8().get(0);
        NativeLightmap.capture(state);assertSame(old,NativeLightmap.current());
        state.ambientColor=new Vector3f(.4f);NativeLightmap.capture(state);
        assertNotSame(old,NativeLightmap.current());assertEquals(original,old.texelsRgba8().get(0));
    }
}
