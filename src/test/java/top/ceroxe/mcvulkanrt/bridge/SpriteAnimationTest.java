package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpriteAnimationTest {
    @Test void followsNativeSequenceTimingAndInterpolationIncludingNonzeroFirstFrame() {
        class Clock implements SpriteAnimation.Clock {
            int frame,sub;
            public int mcvulkanrt$frame() { return frame; }
            public int mcvulkanrt$subFrame() { return sub; }
        }
        var clock=new Clock();
        try(var image=new NativeImage(2,2,false)) {
            image.setPixel(0,0,0xff000000); image.setPixel(1,0,0xffff0000);
            image.setPixel(0,1,0xff00ff00); image.setPixel(1,1,0xff0000ff);
            var animation=new SpriteAnimation(new int[]{3,1,2},new int[]{4,2,3},2,true,clock);
            assertArrayEquals(new byte[]{0,0,(byte)255,(byte)255},animation.rgba(image,1,1));
            long first=animation.revision();clock.sub=2;
            assertNotEquals(first,animation.revision());
            assertArrayEquals(new byte[]{(byte)128,0,(byte)128,(byte)255},animation.rgba(image,1,1));
            clock.frame=1;clock.sub=0;
            assertArrayEquals(new byte[]{(byte)255,0,0,(byte)255},animation.rgba(image,1,1));
            var discrete=new SpriteAnimation(new int[]{3,1},new int[]{4,2},2,false,clock);
            long revision=discrete.revision();clock.sub=1;
            assertEquals(revision,discrete.revision());
        }
    }
}
