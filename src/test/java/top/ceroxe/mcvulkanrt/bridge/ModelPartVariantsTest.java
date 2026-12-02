package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelPartVariantsTest {
    @Test void variantsBelongToOnePartAndKeepExactSpriteAndAlpha() {
        var cubes=List.of(new ModelPart.Cube(0,0,-1,-2,-3,2,4,6,0,0,0,false,64,64,EnumSet.allOf(Direction.class)));
        var atlas=Identifier.withDefaultNamespace("test");
        try(var contents=new SpriteContents(atlas,new FrameSize(2,2),new NativeImage(2,2,true))){
            var a=new TextureAtlasSprite(atlas,contents,16,16,0,0,0){};
            var b=new TextureAtlasSprite(atlas,contents,16,16,8,8,0){};
            var cache=new ModelPartGeometry.BakedVariants();
            var first=cache.resolve(cubes,a,255);
            for(var sprite:new TextureAtlasSprite[]{null,a,b})for(int alpha:new int[]{127,255}){
                var actual=cache.resolve(cubes,sprite,alpha);
                var expected=ModelPartGeometry.decode(cubes,sprite,alpha);
                assertArrayEquals(expected.positions(),actual.positions());
                assertArrayEquals(expected.uv(),actual.uv());
                assertArrayEquals(expected.colors(),actual.colors());
                assertArrayEquals(expected.indices(),actual.indices());
                assertSame(actual,cache.resolve(cubes,sprite,alpha));
                if(sprite!=a||alpha!=255)assertNotSame(first,actual);
            }
            ModelPartGeometry.beginFrame();
            assertSame(first,cache.resolve(cubes,a,255));
            assertNotSame(first,new ModelPartGeometry.BakedVariants().resolve(cubes,a,255));
        }
    }
}
