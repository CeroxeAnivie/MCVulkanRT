package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PixelOpacityTest {
    @Test void anotherAnimationFrameOrSingleTransparentTexelPreventsOpaqueTraversal() {
        try(var image=new NativeImage(2,4,false)) {
            for(int y=0;y<4;y++) for(int x=0;x<2;x++) image.setPixel(x,y,0xffffffff);
            assertTrue(PixelOpacity.opaque(image));
            image.setPixel(1,3,0x00ffffff);
            assertFalse(PixelOpacity.opaque(image));
            image.setPixel(1,3,0xfeffffff);
            assertFalse(PixelOpacity.opaque(image));
        }
    }
}
