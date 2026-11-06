package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import java.util.Set;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RigidModelMeshTest {
    @Test void cachedLocalCubesMatchMinecraftPositionsUvsNormalsTintAndWinding() {
        for(boolean mirror:new boolean[]{false,true}) {
            var cube=new ModelPart.Cube(3,7,-4,-8,-2,8,16,4,.2f,.1f,.3f,mirror,64,64,Set.of(Direction.values()));
            var cache=new RigidModelMesh(List.of(cube));
            for(int color:new int[]{0xff123456,0x8091a2b3,-1}) {
                var local=cache.vertices(color);
                assertSame(local,cache.vertices(color));
                var pose=new PoseStack();pose.translate(12.25,-7.5,30);
                pose.mulPose(new Quaternionf().rotationXYZ(.2f,-.7f,1.1f));pose.scale(mirror?-2:2,.75f,1.25f);
                try(var buffer=new ByteBufferBuilder(8192)) {
                    var builder=new BufferBuilder(buffer,PrimitiveTopology.QUADS,DefaultVertexFormat.ENTITY);
                    cube.compile(pose.last(),builder,0xf000f0,0,color);
                    try(var mesh=builder.buildOrThrow()) {
                        var actual=FeatureVertices.copy(mesh,0,0,0);
                        assertArrayEquals(actual.indices(),local.indices());
                        assertArrayEquals(actual.uv(),local.uv());assertArrayEquals(actual.colors(),local.colors());
                        for(int v=0;v<local.positions().length/3;v++) {
                            var expected=pose.last().pose().transformPosition(local.positions()[v*3],local.positions()[v*3+1],local.positions()[v*3+2],new Vector3f());
                            assertEquals(expected.x,actual.positions()[v*3],1e-5);assertEquals(expected.y,actual.positions()[v*3+1],1e-5);assertEquals(expected.z,actual.positions()[v*3+2],1e-5);
                            var normal=pose.last().transformNormal(new Vector3f(local.normals()[v*3],local.normals()[v*3+1],local.normals()[v*3+2]),new Vector3f());
                            assertEquals(normal.x,actual.normals()[v*3],1f/127);assertEquals(normal.y,actual.normals()[v*3+1],1f/127);assertEquals(normal.z,actual.normals()[v*3+2],1f/127);
                        }
                    }
                }
            }
        }
    }
    @Test void rtxptComparisonIgnoresOnlyUnusedVanillaLightCoordinates() {
        var a=new FeatureVertices(new float[]{0,0,0},new float[]{0,0},new float[]{0,0},new float[]{0,1,0},new int[]{-1},new int[]{0,0,0});
        var b=new FeatureVertices(a.positions(),a.uv(),new float[]{1,1},a.normals(),a.colors(),a.indices());
        assertTrue(a.sameRtxptContent(b));assertFalse(a.same(b));
        var c=new FeatureVertices(new float[]{1,0,0},a.uv(),a.light(),a.normals(),a.colors(),a.indices());
        assertFalse(a.sameRtxptContent(c));
    }
}
