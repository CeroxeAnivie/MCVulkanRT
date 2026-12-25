package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.Rgb;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** One material per sprite. All image work is confined to first use and changed frames. */
public final class SurfaceRoughness {
    public static final float UNSPECIFIED=.72f;
    private SurfaceRoughness() {}
    public static float fallback(Identifier texture){
        if(texture==null||!texture.getNamespace().equals("minecraft"))return UNSPECIFIED;
        String path=texture.getPath();var family=SurfaceFamily.texture(texture);
        return family==SurfaceFamily.FROZEN?FrozenSurface.forName(path.substring(15,path.length()-4)).roughness:family.roughness;
    }
    public static float metallic(Identifier texture){return SurfaceFamily.texture(texture).metal;}
    public static Identifier spriteTexture(Identifier sprite){
        return sprite.withPath(path->(path.startsWith("optifine/")?"":"textures/")+path+".png");
    }
    public static Identifier specularTexture(Identifier base){return LabPbr.sibling(base,"_s");}
    public static Identifier normalTexture(Identifier base){return LabPbr.sibling(base,"_n");}
    static Sample defaults(Identifier base){return new Sample(base,0,0,0,null,null,null,null,null);}
    private static final float[] LINEAR=new float[256];
    static {for(int i=0;i<256;i++){float s=i/255f;LINEAR[i]=s<=.04045f?s/12.92f:(float)Math.pow((s+.055f)/1.055f,2.4);}}
    static short surfaceChannels(int argb){return (short)(((255-(argb>>>16&255))<<8)|((argb>>>8&255)>=230?255:0));}
    static int orm(int c){return (c&255)<<24|(c&0xff00)<<8|Short.toUnsignedInt(surfaceChannels(c));}
    static int emission(int c,int a){
        if(a==0||a==255)return 0xff000000;
        float scale=a*(255f/254f);
        return 0xff000000|Math.round(LINEAR[c>>>16&255]*scale)<<16|Math.round(LINEAR[c>>>8&255]*scale)<<8|Math.round(LINEAR[c&255]*scale);
    }
    static void put(byte[] rgba,int offset,int c){
        rgba[offset]=(byte)(c>>>16);rgba[offset+1]=(byte)(c>>>8);rgba[offset+2]=(byte)c;rgba[offset+3]=(byte)(c>>>24);
    }
    private static TextureAsset texture(long id,int width,int height,byte[] rgba){
        return TextureAsset.builder(id,width,height).pixelsRgba8(rgba).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE)
            .filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.LINEAR).build();
    }
    public static final class Sample {
        private final long id;
        private final int w,h;
        private final float factor,metal;
        private final boolean hasSpec,hasNormal,hasEmission,uniform;
        private LabPbr.Sheet spec,normal,base;
        private SpritePixels sprite;
        private Object rasterKey;
        private TextureAsset pendingSpec,pendingNormal,pendingEmission;
        private long specState,normalState,baseState;
        private boolean initialized;
        private Sample(Identifier name,long id,int w,int h,LabPbr.Sheet s,LabPbr.Sheet n,LabPbr.Sheet base,SpritePixels sprite,Object rasterKey){
            this.rasterKey=rasterKey;
            this.id=id;this.w=w;this.h=h;this.sprite=sprite;this.base=base;spec=s;normal=n;
            hasSpec=s!=null;hasNormal=n!=null;hasEmission=hasSpec&&s.emitting&&(base!=null||sprite!=null);
            uniform=hasSpec&&!s.animated()&&uniformOrm(s);
            int first=uniform?surfaceChannels(s.data[0]):0;
            factor=hasSpec?(uniform?(first>>>8&255)/255f:1):hasNormal?UNSPECIFIED:fallback(name);
            metal=hasSpec?(uniform?(first&255)/255f:1):hasNormal?0:metallic(name);
            update(animated()?LabPbr.tick():0);
            if(!animated()){this.spec=null;this.normal=null;this.base=null;this.sprite=null;this.rasterKey=null;}
        }
        private static boolean uniformOrm(LabPbr.Sheet sheet){
            int first=sheet.data[0]&0xffffff;
            for(int c:sheet.data)if((c&0xffffff)!=first)return false;
            return true;
        }
        public float factor(){return factor;}
        public float metal(){return metal;}
        public TextureAsset texture(){return uniform?null:pendingSpec;}
        public TextureAsset normal(){return pendingNormal;}
        public TextureAsset emissive(){return pendingEmission;}
        public boolean mapped(){return hasNormal||hasSpec;}
        public boolean animated(){return spec!=null&&spec.animated()||normal!=null&&normal.animated()||hasEmission&&(base!=null&&base.animated()||sprite!=null&&sprite.mcvulkanrt$animation()!=null);}
        public MaterialAsset.Builder apply(MaterialAsset.Builder b){
            if(!mapped())return b;
            b.labPbr(true);
            // Even a uniform map has an F0 code. Keep it in a one-pixel texture, not an inferred metal ID.
            if(hasSpec)b.roughness(1).metallic(1).metallicRoughnessTextureId(id);
            else b.roughness(UNSPECIFIED).metallic(0);
            if(hasNormal)b.normalTextureId(id+1);
            if(hasEmission)b.emissive(new Rgb(1,1,1)).emissiveTextureId(id+2);
            return b;
        }
        public void retire(SceneTransaction.Builder tx){retireReplaced(tx,null);}
        /** In-place material updates must not remove texture IDs that the replacement also upserts. */
        public void retireReplaced(SceneTransaction.Builder tx,Sample replacement){
            if(hasSpec&&(replacement==null||!replacement.hasSpec))tx.removeTexture(id);
            if(hasNormal&&(replacement==null||!replacement.hasNormal))tx.removeTexture(id+1);
            if(hasEmission&&(replacement==null||!replacement.hasEmission))tx.removeTexture(id+2);
        }
        public boolean publish(SceneTransaction.Builder tx){
            if(pendingSpec!=null)tx.upsert(pendingSpec);
            if(pendingNormal!=null)tx.upsert(pendingNormal);
            if(pendingEmission!=null)tx.upsert(pendingEmission);
            return pendingSpec!=null||pendingNormal!=null||pendingEmission!=null;
        }
        public void accepted(){pendingSpec=pendingNormal=pendingEmission=null;}
        public boolean unchanged(long ticks){
            if(!animated())return initialized && pendingSpec==null && pendingNormal==null && pendingEmission==null;
            return initialized && pendingSpec==null && pendingNormal==null && pendingEmission==null
                    && (spec==null||spec.state(ticks)==specState)
                    && (normal==null||normal.state(ticks)==normalState)
                    && (!hasEmission||(sprite!=null?sprite.mcvulkanrt$revision():base.state(ticks))==baseState);
        }
        public void update(long ticks){
            if(initialized&&spec==null&&normal==null)return;
            long s=spec==null?0:spec.state(ticks),n=normal==null?0:normal.state(ticks);
            long b=!hasEmission?0:sprite!=null?sprite.mcvulkanrt$revision():base.state(ticks);
            boolean ds=spec!=null&&(!initialized||s!=specState);
            byte[] rasterSpec=null,rasterNormal=null;
            int depth=0;
            if(ds){
                int sw=uniform?1:w,sh=uniform?1:h;
                byte[] bytes=new byte[Math.multiplyExact(sw*sh,4)];
                if(LabPbrAtlas.contains(rasterKey))rasterSpec=new byte[Math.multiplyExact(w*h,4)];
                for(int y=0,i=0;y<h;y++)for(int x=0;x<w;x++,i+=4){
                    int raw=spec.sample(x,y,w,h,s);
                    if(rasterSpec!=null)put(rasterSpec,i,raw);
                    if(!uniform||i==0)put(bytes,i,orm(raw));
                }
                pendingSpec=SurfaceRoughness.texture(id,sw,sh,bytes);
            }
            if(normal!=null&&(!initialized||n!=normalState)){
                byte[] bytes=new byte[Math.multiplyExact(w*h,4)];
                depth=normal.writeNormal(bytes,w,h,n);
                pendingNormal=SurfaceRoughness.texture(id+1,w,h,bytes);
                rasterNormal=bytes;
            }
            if(rasterNormal!=null||rasterSpec!=null)LabPbrAtlas.queue(rasterKey,rasterNormal,rasterSpec,depth);
            if(hasEmission&&(ds||!initialized||b!=baseState)){
                byte[] bytes=new byte[Math.multiplyExact(w*h,4)];
                if(sprite!=null)sprite.mcvulkanrt$writeRgba(w,h,true,bytes);
                for(int y=0,i=0;y<h;y++)for(int x=0;x<w;x++,i+=4){
                    int color=sprite==null?base.sample(x,y,w,h,b):(bytes[i]&255)<<16|(bytes[i+1]&255)<<8|(bytes[i+2]&255);
                    put(bytes,i,emission(color,spec.sample(x,y,w,h,s)>>>24));
                }
                pendingEmission=SurfaceRoughness.texture(id+2,w,h,bytes);
            }
            initialized=true;specState=s;normalState=n;baseState=b;
        }
    }
    public static Sample read(ResourceManager resources,Identifier base,int width,int height,long id,SpriteAnimation clock){
        return read(resources,base,width,height,id,clock,null);
    }
    static Sample read(ResourceManager resources,Identifier base,int width,int height,long id,SpriteAnimation clock,SpritePixels sprite){
        var source=MaterialSource.of(sprite);
        var s=LabPbr.sidecar(resources,base,width,height,clock,true,source);
        var n=LabPbr.sidecar(resources,base,width,height,clock,false,source);
        if(s==null&&n==null)return defaults(MaterialSource.vanilla(resources,base,sprite)?base:null);
        var color=s!=null&&s.emitting&&sprite==null?LabPbr.load(resources,base,width,height,clock,false):null;
        return new Sample(base,id,width,height,s,n,color,sprite,sprite);
    }
    public static Sample standalone(ResourceManager resources,Identifier base,int w,int h,long id,com.mojang.blaze3d.textures.GpuTexture gpu){
        var s=LabPbr.load(resources,specularTexture(base),w,h,null,true);
        var n=LabPbr.load(resources,normalTexture(base),w,h,null,false);
        if(s==null&&n==null)return defaults(MaterialSource.vanilla(resources,base,null)?base:null);
        LabPbrAtlas.standalone(gpu,w,h);
        var color=s!=null&&s.emitting?LabPbr.load(resources,base,w,h,null,false):null;
        return new Sample(base,id,w,h,s,n,color,null,gpu);
    }
}
