package top.ceroxe.mcvulkanrt.bridge;

import java.lang.reflect.*;
import java.util.*;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.platform.NativeImage;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.metadata.animation.*;
import net.minecraft.resources.Identifier;

/** Actual MC metadata validation and AnimationState.tick; no GPU or parallel clock is created. */
public final class NativeSpriteClockFixture implements AutoCloseable,SpriteAnimation.Clock {
    public static final int SIZE=4;
    private final SpriteContents contents;
    private final SpriteContents.AnimationState state;
    private final NativeImage image;
    private final Field frame,subFrame;
    private final int[] indices,durations;
    public final SpriteAnimation animation;

    public NativeSpriteClockFixture(boolean interpolate)throws Exception{
        image=new NativeImage(SIZE*2,SIZE*2,true);
        for(int index=0;index<4;index++)for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++){
            int alpha=switch(index){case 0->((x+y)&1)==0?0:255;case 1->x<2?255:0;case 2->y<2?0:255;default->255;};
            image.setPixel(index%2*SIZE+x,index/2*SIZE+y,alpha<<24|0xffffff);
        }
        var metadata=new AnimationMetadataSection(Optional.of(List.of(new AnimationFrame(2,Optional.of(3)),
                new AnimationFrame(0,Optional.of(5)),new AnimationFrame(1,Optional.of(7)))),Optional.of(SIZE),Optional.of(SIZE),1,interpolate);
        contents=new SpriteContents(Identifier.parse("mcvulkanrt:gpu_alpha_clock"),new FrameSize(SIZE,SIZE),image,Optional.of(metadata),List.of(),Optional.empty());
        Field info=SpriteContents.class.getDeclaredField("animatedTexture");info.setAccessible(true);Object animated=info.get(contents);
        if(animated==null)throw new AssertionError("Native fixture must remain animated");
        Field nativeFrames=animated.getClass().getDeclaredField("frames");nativeFrames.setAccessible(true);
        List<?> validated=(List<?>)nativeFrames.get(animated);indices=new int[validated.size()];durations=new int[validated.size()];
        for(int i=0;i<validated.size();i++){
            var index=validated.get(i).getClass().getDeclaredMethod("index");var time=validated.get(i).getClass().getDeclaredMethod("time");
            index.setAccessible(true);time.setAccessible(true);indices[i]=(Integer)index.invoke(validated.get(i));durations[i]=(Integer)time.invoke(validated.get(i));
        }
        var constructor=SpriteContents.AnimationState.class.getDeclaredConstructors()[0];constructor.setAccessible(true);
        state=(SpriteContents.AnimationState)constructor.newInstance(contents,animated,new Int2ObjectOpenHashMap<>(),new GpuBufferSlice[0]);
        frame=SpriteContents.AnimationState.class.getDeclaredField("frame");frame.setAccessible(true);
        subFrame=SpriteContents.AnimationState.class.getDeclaredField("subFrame");subFrame.setAccessible(true);
        Field row=animated.getClass().getDeclaredField("frameRowSize");row.setAccessible(true);
        Field interpolation=animated.getClass().getDeclaredField("interpolateFrames");interpolation.setAccessible(true);
        animation=new SpriteAnimation(indices,durations,row.getInt(animated),interpolation.getBoolean(animated),this);
    }
    public int mcvulkanrt$frame(){try{return frame.getInt(state);}catch(IllegalAccessException e){throw new AssertionError(e);}}
    public int mcvulkanrt$subFrame(){try{return subFrame.getInt(state);}catch(IllegalAccessException e){throw new AssertionError(e);}}
    public void tick(){state.tick();}
    public byte[] sourceFrame(boolean next){
        int frame=indices[(mcvulkanrt$frame()+(next?1:0))%indices.length];byte[] rgba=new byte[SIZE*SIZE*4];
        for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++){
            int pixel=image.getPixel(frame%2*SIZE+x,frame/2*SIZE+y),offset=(y*SIZE+x)*4;
            rgba[offset]=(byte)(pixel>>>16);rgba[offset+1]=(byte)(pixel>>>8);rgba[offset+2]=(byte)pixel;rgba[offset+3]=(byte)(pixel>>>24);
        }return rgba;
    }
    public int nativeProgressCode(){return animation.interpolate()?(int)((float)mcvulkanrt$subFrame()/durations[mcvulkanrt$frame()]*1000):0;}
    public byte[] productionAlpha(){byte[] bytes=new byte[SIZE*SIZE*4];Arrays.fill(bytes,(byte)255);
        animation.writeRgba(image::getPixel,SIZE,SIZE,false,bytes);return bytes;}
    public void close(){state.close();contents.close();}
}
