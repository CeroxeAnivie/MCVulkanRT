package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowEntityGeometryTest {
    private static BakedQuad quad(int tintIndex) {
        var position=new Vector3f();
        return new BakedQuad(position,position,position,position,0,0,0,0,Direction.UP,
                new BakedQuad.MaterialInfo(null,null,null,tintIndex,false,0));
    }

    @Test void blockModelCaptureIncludesEveryFaceAndUnculledQuad() {
        var quadsByFace=new EnumMap<Direction,List<BakedQuad>>(Direction.class);
        var expected=new ArrayList<BakedQuad>();
        for(var direction:Direction.values()) {
            var quad=quad(-1);quadsByFace.put(direction,List.of(quad));expected.add(quad);
        }
        var unculled=quad(-1);expected.add(unculled);
        BlockStateModelPart part=new BlockStateModelPart() {
            @Override public List<BakedQuad> getQuads(Direction direction) {
                return direction==null?List.of(unculled):quadsByFace.get(direction);
            }
            @Override public boolean useAmbientOcclusion() { return false; }
            @Override public net.minecraft.client.resources.model.sprite.Material.Baked particleMaterial() { return null; }
            @Override public int materialFlags() { return 0; }
        };
        var actual=new ArrayList<BakedQuad>();

        ShadowEntityGeometry.forEachBlockQuad(part,actual::add);

        assertEquals(expected.size(),actual.size());
        for(int i=0;i<expected.size();i++)assertSame(expected.get(i),actual.get(i));
    }

    @Test void blockTintUsesVanillaLayerMultiplicationOnlyForValidTintIndices() {
        int base=0xff804020;
        int[] layers={0xff40c0ff};

        assertEquals(0xff203020,ShadowEntityGeometry.blockColor(base,layers,quad(0)));
        assertEquals(base,ShadowEntityGeometry.blockColor(base,layers,quad(-1)));
        assertEquals(base,ShadowEntityGeometry.blockColor(base,layers,quad(1)));
    }
}
