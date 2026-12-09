package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.AtmosphericFogEnvironment;
import net.minecraft.client.renderer.fog.environment.FogEnvironment;
import net.minecraft.client.renderer.fog.environment.WaterFogEnvironment;
import top.ceroxe.rt.renderer.api.DistanceFogState;

/** Frame-local exterior air, paired with the vanilla camera fog that selected it. */
public record AtmosphericMedium(float extinction, float red, float green, float blue, boolean underwater) {
    public static final RenderStateDataKey<AtmosphericMedium> KEY = RenderStateDataKey.create(() -> "MCVulkanRT exterior air");

    public static boolean samplesAir(FogEnvironment selected, boolean bossFog) {
        return !bossFog && (selected instanceof AtmosphericFogEnvironment || selected instanceof WaterFogEnvironment);
    }

    public static AtmosphericMedium sample(FogData air, boolean underwater) {
        return sample(air, underwater, 1);
    }

    /** Sky accessibility at the eye. Blend light-cell centres so crossing a doorway does not pop the exposure. */
    public static float skyAccess(ClientLevel level, Vec3 eye, BlockPos.MutableBlockPos cell) {
        double x=eye.x-.5, y=eye.y-.5, z=eye.z-.5;
        int bx=(int)Math.floor(x), by=(int)Math.floor(y), bz=(int)Math.floor(z);
        float u=(float)(x-bx), v=(float)(y-by), w=(float)(z-bz), sum=0;
        for(int i=0;i<8;i++) {
            int dx=i&1, dy=(i>>1)&1, dz=i>>2;
            float weight=(dx==0?1-u:u)*(dy==0?1-v:v)*(dz==0?1-w:w);
            sum+=weight*level.getBrightness(LightLayer.SKY,cell.set(bx+dx,by+dy,bz+dz));
        }
        return Math.clamp(sum/15f,0,1);
    }

    public static AtmosphericMedium sample(FogData air, boolean underwater, float skyAccess) {
        // Match 50% transmission at the midpoint of the atmospheric range, independently of view distance.
        double halfDistance = ((double) air.environmentalStart + air.environmentalEnd) * .5;
        if (!Double.isFinite(halfDistance) || air.environmentalEnd <= 0 || air.environmentalEnd == Float.MAX_VALUE) return null;
        float extinction = (float)(Math.log(2) / Math.max(1, halfDistance));
        // Extinction still follows weather. Only the light scattered into the view
        // falls in sheltered air; underwater keeps the actual exterior medium.
        float scatter=underwater?1:.035f+.965f*skyAccess*skyAccess;
        return new AtmosphericMedium(extinction, scatter*linear(air.color.x), scatter*linear(air.color.y), scatter*linear(air.color.z), underwater);
    }

    static float linear(float display) {
        float s = Math.clamp(display, 0f, 1f);
        return s <= .04045f ? s / 12.92f : (float)Math.pow((s + .055f) / 1.055f, 2.4);
    }

    /** Append the std140 vec4 at byte 48 after vanilla's 40-byte prefix, including for FogMode.NONE. */
    public static void writeUniform(ByteBuffer buffer, AtmosphericMedium air) {
        buffer.putLong(0);
        if (air == null) buffer.putLong(0).putLong(0);
        else buffer.putFloat(air.red).putFloat(air.green).putFloat(air.blue)
                .putFloat(air.underwater ? -air.extinction : air.extinction);
    }

    public static DistanceFogState frameFog(FogData camera, AtmosphericMedium air) {
        var range = DistanceFogState.builder();
        if (air != null && !air.underwater) range.color(air.red, air.green, air.blue);
        else range.color(linear(camera.color.x), linear(camera.color.y), linear(camera.color.z));
        range.opacity(Math.clamp(camera.color.w, 0f, 1f)).cylindricalRange(camera.renderDistanceStart, camera.renderDistanceEnd);
        if (air != null) range.exteriorMedium(air.extinction, air.red, air.green, air.blue);
        if (air != null && !air.underwater) range.sphericalRange(Float.MAX_VALUE, Float.MAX_VALUE);
        else range.sphericalRange(camera.environmentalStart, camera.environmentalEnd);
        return range.build();
    }
}
