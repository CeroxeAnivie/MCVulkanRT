package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.util.Arrays;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Raw data textures, never sRGB or premultiplied. Each sidecar owns its frame layout. */
final class LabPbr {
    private LabPbr() {}
    static long tick(){var client=net.minecraft.client.Minecraft.getInstance();return client==null||client.level==null?0:client.level.getGameTime();}
    static int emission(int argb){int a=argb>>>24;return a==255?0:a;}
    static Identifier sibling(Identifier base,String suffix){
        if(base==null||!base.getPath().endsWith(".png"))return null;
        return base.withPath(p->p.substring(0,p.length()-4)+suffix+".png");
    }
    static final class Sheet {
        final int width,height,columns,stride;
        final int[] data,frames,ends;
        final boolean spec,blend,emitting;
        final SpriteAnimation parent;
        Sheet(int w,int h,int columns,int[] data,int[] frames,int[] ends,boolean blend,boolean spec,SpriteAnimation parent){
            width=w;height=h;this.columns=columns;stride=columns*w;this.data=data;this.frames=frames;this.ends=ends;
            this.blend=blend;this.spec=spec;this.parent=parent;
            boolean emits=false;
            if(spec)for(int c:data)if(emission(c)!=0){emits=true;break;}
            emitting=emits;
        }
        boolean animated(){return parent!=null||frames.length>1;}
        // The display page only needs a depth bound for non-flat frames. Collect it
        // while writing the same RGBA bytes used for RT; don't rescan on upload.
        int writeNormal(byte[] rgba,int w,int h,long state){
            int low=255,high=0;
            for(int y=0,i=0;y<h;y++)for(int x=0;x<w;x++,i+=4){
                int pixel=sample(x,y,w,h,state),a=pixel>>>24;
                SurfaceRoughness.put(rgba,i,pixel);
                low=Math.min(low,a);high=Math.max(high,a);
            }
            return high==low?0:255-low;
        }
        // Pack current and next cell with interpolation fraction, with no frame-path allocation.
        long state(long ticks){
            if(parent!=null)return parent.materialState();
            if(frames.length==1)return frames[0];
            int time=Math.floorMod(ticks,ends[ends.length-1]);
            int i=Arrays.binarySearch(ends,time+1);if(i<0)i=~i;
            int start=i==0?0:ends[i-1];
            int fraction=blend?(int)(256L*(time-start)/(ends[i]-start)):0;
            return pack(frames[i],frames[(i+1)%frames.length],fraction);
        }
        static long pack(int current,int next,int fraction){return current|(fraction==0?0:((long)next<<28)|((long)fraction<<56));}
        int sample(int x,int y,int w,int h,long state){
            int sx=w==width?x:(int)((2L*x+1)*width/(2L*w));
            int sy=h==height?y:(int)((2L*y+1)*height/(2L*h));
            int pixel=sy*stride+sx,frame=(int)state&0xfffffff;
            int a=data[pixel+frame%columns*width+frame/columns*height*stride];
            int weight=(int)(state>>>56);if(weight==0)return a;
            int next=(int)(state>>>28)&0xfffffff;
            int b=data[pixel+next%columns*width+next/columns*height*stride];
            return mix(a,b,weight,spec);
        }
    }
    private static int group(int channel,int v){
        return switch(channel){case 1->Math.max(0,v-229);case 2->v<65?0:1;default->v==255?1:0;};
    }
    static int reduceCode(int channel,int a,int b,int c,int d){
        int i=group(channel,a),j=group(channel,b),k=group(channel,c),l=group(channel,d);
        if(i==j&&i==k&&i==l)return (a+b+c+d+2)>>2;
        int winner=i;
        if(i!=j&&i!=k&&i!=l){if(j==k||j==l)winner=j;else if(k==l)winner=k;}
        int sum=0,n=0;
        if(i==winner){sum+=a;n++;}if(j==winner){sum+=b;n++;}
        if(k==winner){sum+=c;n++;}if(l==winner){sum+=d;n++;}
        return (sum+n/2)/n;
    }
    // Never interpolate across conductor IDs, porosity/SSS or the no-emission sentinel.
    static int mix(int a,int b,int weight,boolean spec){
        int out=0;
        for(int shift=0;shift<=24;shift+=8){
            int x=a>>>shift&255,y=b>>>shift&255;
            boolean discrete=spec&&switch(shift){case 8->x>=230||y>=230;case 0->(x<65)!=(y<65);case 24->x==255||y==255;default->false;};
            out|=(discrete?(weight<128?x:y):((x*(256-weight)+y*weight+128)>>8))<<shift;
        }
        return out;
    }
    static Sheet sidecar(ResourceManager resources,Identifier base,int w,int h,SpriteAnimation clock,boolean spec,MaterialSource source){
        String suffix=spec?"_s":"_n";
        var id=MaterialSource.side(resources,base,source,suffix);
        return load(resources,id,w,h,clock,spec,id==null||id.equals(sibling(base,suffix))?null:source);
    }
    static Sheet load(ResourceManager resources,Identifier id,int width,int height,SpriteAnimation clock,boolean spec){
        return load(resources,id,width,height,clock,spec,null);
    }
    private static Sheet load(ResourceManager resources,Identifier id,int width,int height,SpriteAnimation clock,boolean spec,MaterialSource source){
        if(id==null)return null;
        var resource=resources.getResource(id).orElse(null);if(resource==null)return null;
        // NativeImage supplies 255 for missing alpha: no displacement on normals,
        // no emission on specular maps. Never infer channels or reorient authored RG.
        try(var stream=resource.open();var image=NativeImage.read(stream)){
            int sw=image.getWidth(),sh=image.getHeight(),w=sw,h=sh;
            if(source!=null&&source.region()!=null){
                // Unstitcher creates a static sprite from a rectangle of the original PNG.
                var r=source.region();double sx=sw/source.divisorX(),sy=sh/source.divisorY();
                int x0=(int)Math.floor(r.x()*sx),y0=(int)Math.floor(r.y()*sy);
                w=(int)Math.floor(r.width()*sx);h=(int)Math.floor(r.height()*sy);
                if(w<=0||h<=0||x0<0||y0<0||x0>sw-w||y0>sh-h)throw new IOException("Invalid region");
                int[] cropped=new int[Math.multiplyExact(w,h)];
                for(int y=0,i=0;y<h;y++)for(int x=0;x<w;x++)cropped[i++]=image.getPixel(x0+x,y0+y);
                return new Sheet(w,h,1,cropped,new int[]{0},new int[]{1},false,spec,null);
            }
            var meta=resource.metadata().getSection(AnimationMetadataSection.TYPE).orElse(null);
            SpriteAnimation parent=null;
            if(meta!=null){var frame=meta.calculateFrameSize(sw,sh);w=frame.width();h=frame.height();}
            else if(clock!=null && sw==width*clock.columns() && sh%height==0 && (sw!=width||sh!=height)){
                int count=clock.columns()*(sh/height);
                if(Arrays.stream(clock.frames()).allMatch(i->i<count)){w=width;h=height;parent=clock;}
            }
            if(w<=0||h<=0||sw%w!=0||sh%h!=0)throw new IOException("Bad frame dimensions");
            int columns=sw/w,count=Math.multiplyExact(columns,sh/h);
            var sequence=meta==null?null:meta.frames().orElse(null);
            int size=sequence!=null?sequence.size():meta==null?1:count;
            int[] frames=new int[size],ends=new int[size];int used=0,time=0;
            for(int i=0;i<size;i++){
                int index=sequence==null?i:sequence.get(i).index();
                int duration=meta==null?1:sequence==null?meta.defaultFrameTime():sequence.get(i).timeOr(meta.defaultFrameTime());
                if(index<0||index>=count||duration<1)continue;
                frames[used]=index;ends[used++]=time=Math.addExact(time,duration);
            }
            if(used==0)throw new IOException("No usable frames");
            if(meta!=null&&clock!=null&&used==size&&columns==clock.columns()&&meta.interpolatedFrames()==clock.interpolate()
                    &&Arrays.equals(frames,clock.frames())){
                int[] durations=clock.durations();boolean matches=true;
                for(int i=0;i<used;i++)if(ends[i]-(i==0?0:ends[i-1])!=durations[i]){matches=false;break;}
                if(matches)parent=clock;
            }
            int[] data=new int[Math.multiplyExact(sw,sh)];
            for(int y=0,i=0;y<sh;y++)for(int x=0;x<sw;x++)data[i++]=image.getPixel(x,y);
            return new Sheet(w,h,columns,data,Arrays.copyOf(frames,used),Arrays.copyOf(ends,used),meta!=null&&meta.interpolatedFrames(),spec,parent);
        }catch(IOException|RuntimeException ex){MCVulkanRTClient.LOG.warn("Ignoring invalid material map {}: {}",id,ex.toString());return null;}
    }
}
