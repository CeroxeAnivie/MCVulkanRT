package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.Proxy;
import java.util.List;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;
import static org.junit.jupiter.api.Assertions.*;

class FeatureCaptureSourcesTest {
    private static final class Buffer {
        int count;
        final VertexConsumer vertices=(VertexConsumer)Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(),
                new Class<?>[]{VertexConsumer.class,BufferBuilderAccess.class},(proxy,method,args)->{
                    if(method.getName().equals("mcvulkanrt$vertices"))return count;
                    throw new AssertionError(method);
                });
    }
    @BeforeEach void begin(){FeatureGeometry.begin(new CameraRenderState());}
    @AfterEach void end(){FeatureGeometry.end();}

    @Test void nativeBuilderSwitchesKeepEachEntitysExactRangesAndSkipEmptySubmits(){
        Object ownerA=new Object(),ownerB=new Object(),nodeA=new Object(),nodeB=new Object();
        FeatureCaptureSources.mark(nodeA,ownerA);FeatureCaptureSources.mark(nodeB,ownerB);
        var a=new Buffer();var b=new Buffer();a.count=4;
        FeatureCaptureSources.begin(nodeA);
        FeatureCaptureSources.track(a.vertices);a.count=8;FeatureCaptureSources.track(a.vertices);
        FeatureCaptureSources.track(b.vertices);b.count=4;FeatureCaptureSources.end();
        FeatureCaptureSources.begin(nodeB);FeatureCaptureSources.track(a.vertices);a.count=12;FeatureCaptureSources.end();
        FeatureCaptureSources.begin(nodeB);FeatureCaptureSources.track(b.vertices);FeatureCaptureSources.end();
        FeatureCaptureSources.flushing(a.vertices);
        assertEquals(List.of(new RetainedFeatureCapture.Span(ownerA,4,8),new RetainedFeatureCapture.Span(ownerB,8,12)),FeatureCaptureSources.spans());
        FeatureCaptureSources.flushed(a.vertices);assertTrue(FeatureCaptureSources.spans().isEmpty());
        FeatureCaptureSources.flushing(b.vertices);
        assertEquals(List.of(new RetainedFeatureCapture.Span(ownerA,0,4)),FeatureCaptureSources.spans());
        FeatureCaptureSources.flushed(b.vertices);
    }

    @Test void flushDuringAnActiveCaptureAndNestedCaptureDoNotOverlapOrRetainOldNodes(){
        Object outer=new Object(),inner=new Object(),outerOwner=new Object(),innerOwner=new Object();
        FeatureCaptureSources.mark(outer,outerOwner);FeatureCaptureSources.mark(inner,innerOwner);
        var buffer=new Buffer();
        FeatureCaptureSources.begin(outer);FeatureCaptureSources.track(buffer.vertices);buffer.count=4;
        FeatureCaptureSources.flushing(buffer.vertices);
        assertEquals(List.of(new RetainedFeatureCapture.Span(outerOwner,0,4)),FeatureCaptureSources.spans());
        FeatureCaptureSources.flushed(buffer.vertices);
        FeatureCaptureSources.begin(inner);FeatureCaptureSources.track(buffer.vertices);buffer.count=8;FeatureCaptureSources.end();
        FeatureCaptureSources.track(buffer.vertices);buffer.count=12;FeatureCaptureSources.end();
        FeatureCaptureSources.flushing(buffer.vertices);
        assertEquals(List.of(new RetainedFeatureCapture.Span(innerOwner,4,8),new RetainedFeatureCapture.Span(outerOwner,8,12)),FeatureCaptureSources.spans());
        RigidFeatureCapture.clear();assertNull(FeatureCaptureSources.owner(outer));assertTrue(FeatureCaptureSources.spans().isEmpty());
    }
}
