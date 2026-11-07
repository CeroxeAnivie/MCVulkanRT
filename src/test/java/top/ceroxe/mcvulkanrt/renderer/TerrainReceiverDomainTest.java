package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import top.ceroxe.rt.renderer.api.NativeLightingPublication;
import static org.junit.jupiter.api.Assertions.*;

class TerrainReceiverDomainTest {
    private static SectionRange support(int x) { return new SectionRange(x-1,-1,-1,x+1,1,1); }
    @Test void onlyNativeReceiversExpandSourceSupportAndNewOffscreenGeometryKeepsAllSecondaryRoles() {
        var domain=new TerrainReceiverDomain();var output=new ArrayList<NativeLightingPublication.Instance>();
        domain.begin();domain.select(1,support(0),1,output);domain.introduce(1,output);domain.introduce(2,output);domain.finish(output);
        assertEquals(support(0),domain.range());assertEquals(2,output.size());
        assertEquals(23,output.getFirst().roles());assertEquals(22,output.getLast().roles());
        assertEquals(2,output.getLast().id());assertEquals(2|4|16,output.getLast().roles());
    }
    @Test void turnAndFadePublishOnlyAttributeDeltasWithoutLosingOffscreenShadows() {
        var domain=new TerrainReceiverDomain();var output=new ArrayList<NativeLightingPublication.Instance>();
        domain.begin();domain.select(1,support(0),1,output);domain.finish(output);output.clear();
        domain.begin();domain.select(2,support(200),.5f,output);domain.finish(output);
        assertEquals(support(200),domain.range());assertEquals(2,output.size());
        assertEquals(new NativeLightingPublication.Instance(2,23,.5f,0,1,1,0,0),output.getFirst());
        assertEquals(NativeLightingPublication.Instance.shadowOnly(1),output.getLast());output.clear();
        domain.begin();domain.select(2,support(200),.5f,output);domain.finish(output);assertTrue(output.isEmpty());
        domain.begin();domain.select(2,support(200),0,output);domain.finish(output);
        assertEquals(1,output.size());assertEquals(0,output.getFirst().visibility());assertEquals(23,output.getFirst().roles());
    }
    @Test void stableIdentitySurvivesNativeMeshReplacementWithoutRoleRepublish() {
        var domain=new TerrainReceiverDomain();var output=new ArrayList<NativeLightingPublication.Instance>();
        domain.begin();domain.select(73,support(0),1,output);domain.finish(output);output.clear();
        domain.begin();domain.select(73,support(4),1,output);domain.introduce(73,output);domain.finish(output);
        assertTrue(output.isEmpty());assertEquals(support(4),domain.range());
    }
    @Test void genuineRemovalDoesNotPublishAnAttributeForADeletedInstanceAndEmptySupportStaysEmpty() {
        var domain=new TerrainReceiverDomain();var output=new ArrayList<NativeLightingPublication.Instance>();
        domain.begin();domain.select(1,support(0),1,output);domain.finish(output);output.clear();
        domain.forget(1);domain.begin();domain.finish(output);assertTrue(output.isEmpty());
        assertEquals(new SectionRange(Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE),domain.range());
        domain.clear();domain.begin();domain.select(1,support(0),1,output);domain.finish(output);assertEquals(1,output.size());
    }
    @Test void featureReceiverClassificationExcludesRasterCulledAndTransparentPartsButPreservesShadowBits() {
        var opaque=new FeatureGeometry.Material(null,true,false);var translucent=new FeatureGeometry.Material(null,true,true);
        var visible=new FeatureGeometry.Part(opaque,null,3);var offscreen=new FeatureGeometry.Part(opaque,null,2);
        var blended=new FeatureGeometry.Part(translucent,null,3);
        assertEquals(23,FeatureScene.roles(visible));assertEquals(22,FeatureScene.roles(offscreen));
        assertEquals(22,FeatureScene.roles(blended));
    }
}
