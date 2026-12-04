package top.ceroxe.mcvulkanrt.renderer;

import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class PipelineCoverageGpuTest {
    @Test void textureAndFragmentCutoffsDifferOnTheSameBlendedDraw() throws Exception {
        try(var fixture=new AtlasShadowGpuFixture()){
            int[] colors=new int[4];Arrays.fill(colors,0x60ffffff);
            byte[] texel={-1,-1,-1,-1};
            var surface=MaterialAsset.builder(2).baseColorTextureId(2).doubleSided(true)
                    .blendMode(MaterialAsset.BlendMode.TRANSLUCENT).alphaCutoff(.5f);
            var caster=AtlasShadowGpuFixture.caster(2);
            var fragment=fixture.render(fixture.transaction().upsert(AtlasShadowGpuFixture.texture(2,1,texel))
                    .upsert(AtlasShadowGpuFixture.blocker(2,2,colors))
                    .upsert(surface.alphaTestSource(MaterialAsset.AlphaTestSource.FRAGMENT).build()),caster);
            assertArrayEquals(fixture.clear(),fragment,"Final alpha is below the discard threshold");
            var texture=fixture.render(fixture.transaction().upsert(surface.alphaTestSource(MaterialAsset.AlphaTestSource.COLOR_TEXTURE).build()),caster);
            assertTrue(AtlasShadowGpuFixture.differentPixels(fragment,texture)>20,"Source texel survives, vertex alpha casts a fractional shadow");
            texel[3]=32;
            assertArrayEquals(fixture.clear(),fixture.render(fixture.transaction().upsert(AtlasShadowGpuFixture.texture(2,1,texel)),caster));
        }
    }
}
