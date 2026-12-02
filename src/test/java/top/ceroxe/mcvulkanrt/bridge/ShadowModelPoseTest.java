package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowModelPoseTest {
    static Submit<Integer> submit(int depth,int seed) {
        var cube=new ModelPart.Cube(0,0,-1,-2,-3,2,4,6,0,0,0,false,64,64,EnumSet.allOf(Direction.class));
        var part=new ModelPart(List.of(cube),Map.of());
        for(int i=1;i<depth;i++) {
            part=new ModelPart(List.of(),Map.of("child",part));
            part.setPos(i,2*i,-i);
            part.setRotation(0.07f*i,0.13f*i,-0.04f*i);
        }
        var model=new Model<Integer>(part,id->null) {
            @Override public void setupAnim(Integer state) { root().yRot=state*0.11f; }
        };
        var root=new PoseStack();
        root.translate(seed*0.5f,-seed,seed+2);
        if((seed&1)!=0)root.scale(-2f,0.5f,3f);
        return new Submit<>(null,root.last(),model,seed,0x00f00000|seed,65536+seed,0xff908070+seed,null,null);
    }

    static void drawFresh(Submit<Integer> submit,VertexConsumer vertices) {
        var pose=new PoseStack();
        pose.last().set(submit.pose());
        submit.model().setupAnim(submit.state());
        submit.model().renderToBuffer(pose,vertices,submit.lightCoords(),submit.overlayCoords(),submit.tintedColor());
    }

    private static VertexConsumer record(List<List<Object>> vertices,Runnable onFirstVertex) {
        return (VertexConsumer)Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(),new Class<?>[]{VertexConsumer.class},
                (proxy,method,args)->{
                    assertEquals("addVertex",method.getName());
                    assertEquals(11,args.length);
                    vertices.add(List.of(args));
                    if(vertices.size()==1 && onFirstVertex!=null)onFirstVertex.run();
                    return null;
                });
    }

    private static List<List<Object>> reference(Submit<Integer> submit) {
        var vertices=new ArrayList<List<Object>>();
        drawFresh(submit,record(vertices,null));
        assertEquals(24,vertices.size());
        return vertices;
    }

    @Test void changingDepthTransformsAndLightingMatchFreshStackForEveryVertex() {
        int seed=0;
        for(int depth:new int[]{1,4,2,7,1,6}) {
            var submit=submit(depth,seed++);
            var expected=reference(submit);
            var actual=new ArrayList<List<Object>>();
            ShadowEntityGeometry.renderShadowModel(submit,record(actual,null));
            assertEquals(expected,actual);
        }
    }

    @Test void nestedDrawKeepsBothModelsPoses() {
        var outer=submit(5,1);
        var inner=submit(3,8);
        var expectedOuter=reference(outer);
        var expectedInner=reference(inner);
        var outerVertices=new ArrayList<List<Object>>();
        var innerVertices=new ArrayList<List<Object>>();
        ShadowEntityGeometry.renderShadowModel(outer,record(outerVertices,
                ()->ShadowEntityGeometry.renderShadowModel(inner,record(innerVertices,null))));
        assertEquals(expectedOuter,outerVertices);
        assertEquals(expectedInner,innerVertices);
    }

    @Test void failedDrawDoesNotAffectNextModel() {
        var failure=new IllegalStateException("vertex rejected");
        var thrown=assertThrows(IllegalStateException.class,()->ShadowEntityGeometry.renderShadowModel(
                submit(6,9),record(new ArrayList<>(),()->{throw failure;})));
        assertSame(failure,thrown);
        var next=submit(2,4);
        var expected=reference(next);
        var actual=new ArrayList<List<Object>>();
        ShadowEntityGeometry.renderShadowModel(next,record(actual,null));
        assertEquals(expected,actual);
    }
}
