package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowShadersTest {
    @Test void hostShadersCompileAgainstPublished422Abi() {
        assertNull(ShadowShaders.replacement("assets/rtrenderer/shaders/spv/base/gpuscene_gpuscene.rahit.spv"));
        for (String stage : new String[]{"rgen", "rchit"}) {
            byte[] spirv = ShadowShaders.replacement("assets/rtrenderer/shaders/spv/base/gpuscene_gpuscene." + stage + ".spv");
            assertEquals(0x07230203, ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN).getInt());
        }
        ShadowShaders.requireInstalled();
        assertThrows(IllegalStateException.class, () -> ShadowShaders.replacement(
                "assets/rtrenderer/shaders/spv/base-hdr/gpuscene_gpuscene.rgen.spv"));
    }
}
