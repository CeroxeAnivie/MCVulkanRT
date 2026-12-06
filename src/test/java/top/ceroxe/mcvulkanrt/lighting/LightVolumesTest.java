package top.ceroxe.mcvulkanrt.lighting;

import java.util.Random;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightVolumesTest {
    private static final BlockLightIndex.SectionRange RANGE=new BlockLightIndex.SectionRange(-2,-1,0,0,1,1);

    @Test void clippedBeamsProduceIdenticalPackedLightsAndStableIds() {
        var random=new Random(20261206);
        var actual=new DynamicLightBuffer();var reference=new DynamicLightBuffer();
        Object owner=new Object();
        for(int trial=0;trial<400;trial++) {
            Vec3 from=new Vec3(random.nextInt(129)-64,random.nextInt(129)-64,random.nextInt(129)-64);
            Vec3 to=new Vec3(random.nextInt(129)-64,random.nextInt(129)-64,random.nextInt(129)-64);
            switch(trial%5){
                case 0 -> {from=new Vec3(-64,-16,0);to=new Vec3(64,-16,0);}
                case 1 -> {from=new Vec3(64,32,16);to=new Vec3(-64,32,16);}
                case 2 -> {from=new Vec3(16,32,32);to=new Vec3(-32,-16,0);}
                default -> {}
            }
            var range=trial%11==0?null:RANGE;
            actual.begin();reference.begin();
            LightVolumes.segment(actual,owner,from,to,12,0x67abff,range);
            var delta=to.subtract(from);int steps=(int)Math.ceil(delta.length()/2);
            for(int i=0;steps>0 && i<=steps;i++){
                var p=from.add(delta.scale(i/(double)steps));
                if(range!=null && !range.contains(new BlockLightIndex.Section((int)Math.floor(p.x/16),
                        (int)Math.floor(p.y/16),(int)Math.floor(p.z/16))))continue;
                reference.addKeyedObservation(owner,(1<<28)+i,p.x,p.y,p.z,12,0x67abff,.2f);
            }
            assertEquals(reference.finish(null).bytes(),actual.finish(null).bytes(),"beam "+trial);
        }
    }

    @Test void longCrossingKeepsTheOriginalLatticeAndDisjointBeamDoesNoWork() {
        var from=new Vec3(-4096,0,8);var delta=new Vec3(8192,0,0);
        var crossing=LightVolumes.sampleWindow(from,delta,4096,RANGE);
        assertEquals(2032,crossing.first());assertEquals(2056,crossing.last());
        var outside=LightVolumes.sampleWindow(new Vec3(-4096,0,-1),delta,4096,RANGE);
        assertTrue(outside.first()>outside.last());
    }
}
