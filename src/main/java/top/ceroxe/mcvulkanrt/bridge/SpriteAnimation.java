package top.ceroxe.mcvulkanrt.bridge;

import java.util.Objects;

/** Borrow the native animation clock and validated frame sequence; never run a second clock. */
public record SpriteAnimation(int[] frames, int[] durations, int columns, boolean interpolate, Clock clock) {
    public interface Clock { int mcvulkanrt$frame(); int mcvulkanrt$subFrame(); }
    public interface Frame { int mcvulkanrt$index(); int mcvulkanrt$time(); }

    public SpriteAnimation {
        frames = Objects.requireNonNull(frames, "frames").clone();
        durations = Objects.requireNonNull(durations, "durations").clone();
        Objects.requireNonNull(clock, "clock");
        if (frames.length == 0 || frames.length != durations.length || columns < 1) {
            throw new IllegalArgumentException("Invalid sprite animation layout");
        }
        for (int i = 0; i < frames.length; i++) {
            if (frames[i] < 0 || durations[i] < 1) {
                throw new IllegalArgumentException("Sprite animation frames and durations must be nonnegative and positive respectively");
            }
        }
    }

    public int[] frames() { return frames.clone(); }
    public int[] durations() { return durations.clone(); }

    public long revision() {
        int frame=clock.mcvulkanrt$frame();
        return ((long)frame<<32) | (interpolate ? clock.mcvulkanrt$subFrame() : 0);
    }
    public int currentFrameIndex() { return frames[clock.mcvulkanrt$frame()]; }
    long materialState(){
        int frame=clock.mcvulkanrt$frame();
        int fraction=interpolate?(int)(256L*clock.mcvulkanrt$subFrame()/durations[frame]):0;
        return LabPbr.Sheet.pack(frames[frame],frames[(frame+1)%frames.length],fraction);
    }
    public int columns() { return columns; }
    public boolean writeRgba(SpritePixelWriter.Pixels pixels,int width,int height,boolean rgb,byte[] destination) {
        int frame=clock.mcvulkanrt$frame(),current=frames[frame],next=frames[(frame+1)%frames.length];
        float blend=interpolate?(int)((float)clock.mcvulkanrt$subFrame()/durations[frame]*1000)/1000f:0;
        return SpritePixelWriter.write(pixels,width,height,current,next,columns,blend,rgb,destination);
    }
}
