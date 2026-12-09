package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/** Maps are text geometry drawn with the host lightmap, not opaque terrain receivers. */
final class FramedMapLight {
    private static final int SLOTS=1024;
    private static final long[] positions=new long[SLOTS],expires=new long[SLOTS];
    private static final byte[] faces=new byte[SLOTS],values=new byte[SLOTS];
    static void clear(){Arrays.fill(expires,Long.MIN_VALUE);}
    static int sample(ClientLevel level,ItemFrameRenderState state,int packed,PracticalLights.Nearby lights,int ox,int oy,int oz){
        if(lights.count==0 || LightCoordsUtil.block(packed)>=14 || state.distanceToCameraSq>32*32)return packed;
        var dir=state.direction;long pos=BlockPos.containing(state.x,state.y,state.z).asLong();
        int h=(int)((pos^(pos>>>31))*0x9e3779b9),slot=(h^(h>>>16)^dir.ordinal())&(SLOTS-1);
        long tick=level.getGameTime();
        if(positions[slot]!=pos || faces[slot]!=dir.ordinal() || expires[slot]<=tick){
            var start=new Vec3(state.x+dir.getStepX()*.08,state.y+dir.getStepY()*.08,state.z+dir.getStepZ()*.08);
            float strongest=0f;
            for(int i=0;i<lights.count;i++){
                if(lights.component(i,3)<=0)continue;
                double x=ox+lights.component(i,0),y=oy+lights.component(i,1),z=oz+lights.component(i,2);
                double dx=x-start.x,dy=y-start.y,dz=z-start.z,d2=dx*dx+dy*dy+dz*dz;
                if(d2<.01 || d2>24*24)continue;
                double facing=(dx*dir.getStepX()+dy*dir.getStepY()+dz*dir.getStepZ())/Math.sqrt(d2);
                float strength=(float)(facing/(d2+3.));if(strength<=strongest)continue;
                var hit=level.clip(new ClipContext(start,new Vec3(x,y,z),ClipContext.Block.VISUAL,ClipContext.Fluid.NONE,CollisionContext.empty()));
                if(hit.getType()==HitResult.Type.MISS || hit.getBlockPos().equals(BlockPos.containing(x,y,z)))strongest=strength;
            }
            // The host lightmap already includes warm block light; use a diffuse paper
            // response, not full-bright ink. Store smooth light to avoid visible tile bands.
            values[slot]=(byte)Math.min(208,Math.round(240*Math.sqrt(Math.min(1.,strongest*57.))));
            positions[slot]=pos;faces[slot]=(byte)dir.ordinal();expires[slot]=tick+6+(slot&3);
        }
        return LightCoordsUtil.smoothPack(Math.max(Byte.toUnsignedInt(values[slot]),LightCoordsUtil.smoothBlock(packed)),LightCoordsUtil.smoothSky(packed));
    }
    private FramedMapLight(){}
}
