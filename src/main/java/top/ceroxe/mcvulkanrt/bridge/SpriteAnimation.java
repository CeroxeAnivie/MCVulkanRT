package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;

/** Borrow the native animation clock and validated frame sequence; never run a second clock. */
public record SpriteAnimation(int[] frames, int[] durations, int columns, boolean interpolate, Clock clock) {
    public interface Clock { int mcvulkanrt$frame(); int mcvulkanrt$subFrame(); }
    public interface Frame { int mcvulkanrt$index(); int mcvulkanrt$time(); }
    public long revision() {
        int frame=clock.mcvulkanrt$frame();
        return ((long)frame<<32) | (interpolate ? clock.mcvulkanrt$subFrame() : 0);
    }
    public boolean writeRgba(SpritePixelWriter.Pixels pixels,int width,int height,boolean rgb,byte[] destination) {
        int frame=clock.mcvulkanrt$frame(),current=frames[frame],next=frames[(frame+1)%frames.length];
        float blend=interpolate?(int)((float)clock.mcvulkanrt$subFrame()/durations[frame]*1000)/1000f:0;
        return SpritePixelWriter.write(pixels,width,height,current,next,columns,blend,rgb,destination);
    }
    public byte[] rgba(NativeImage image,int width,int height) {
        int frame=clock.mcvulkanrt$frame(), current=frames[frame], next=frames[(frame+1)%frames.length];
        // Match the native animation shader's quantized interpolation factor.
        float blend=interpolate ? (int)((float)clock.mcvulkanrt$subFrame()/durations[frame]*1000)/1000f : 0;
        byte[] result=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        int x0=current%columns*width,y0=current/columns*height,x1=next%columns*width,y1=next/columns*height;
        for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
            int a=image.getPixel(x0+x,y0+y),b=blend==0 ? a : image.getPixel(x1+x,y1+y),offset=(y*width+x)*4;
            for(int channel=0;channel<4;channel++) {
                int shift=channel==3 ? 24 : 16-channel*8;
                result[offset+channel]=(byte)Math.round(((a>>>shift)&255)*(1-blend)+((b>>>shift)&255)*blend);
            }
        }
        return result;
    }
}
