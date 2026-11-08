package top.ceroxe.mcvulkanrt.bridge;

/** Reuses the owned upload bytes; compares only channels used by this selected tile. */
public final class SpritePixelWriter {
    @FunctionalInterface public interface Pixels { int get(int x,int y); }
    private SpritePixelWriter() {}
    public static boolean write(Pixels pixels,int width,int height,int current,int next,int columns,
            float blend,boolean rgb,byte[] destination) {
        if(destination.length!=Math.multiplyExact(Math.multiplyExact(width,height),4))
            throw new IllegalArgumentException("Sprite destination byte count");
        int x0=current%columns*width,y0=current/columns*height,x1=next%columns*width,y1=next/columns*height;
        boolean changed=false;
        for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
            int a=pixels.get(x0+x,y0+y),b=blend==0?a:pixels.get(x1+x,y1+y),offset=(y*width+x)*4;
            for(int channel=rgb?0:3;channel<4;channel++) {
                int shift=channel==3?24:16-channel*8;
                byte value=(byte)Math.round(((a>>>shift)&255)*(1-blend)+((b>>>shift)&255)*blend);
                if(destination[offset+channel]!=value){destination[offset+channel]=value;changed=true;}
            }
        }
        return changed;
    }
}
