package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.shaders.ShaderType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.lwjgl.opengl.GL45C.*;

/** Light-space geometry, not a cache of lit pixels. Two bracketing angular
 * samples form a continuous function of the light direction. Either sample
 * can be constructed from scratch without seeing any previous camera frame. */
final class DirectionalCasterField implements AutoCloseable, OffscreenTerrain.CasterVisitor {
    static final int UNIT=12;
    static final double STEP=1./1024;
    static final int DEPTH_SPAN=4096;
    private static final int DRY=DisplayShaderLayout.BLOCKS.indexOf("DrySurfaceFrame");
    private int depth, fbo, vao, indices, origins, commands, program, nearest, capacity, emptyDry;
    private final Page[] pages={new Page(),new Page()};
    final LocalCasterField local=new LocalCasterField();
    private final LocalFeatureCasters dynamic=new LocalFeatureCasters();
    private final ArrayList<Batch> batches=new ArrayList<>();
    private int side, maxIndices;
    private float density;
    private int ox,oy,oz;
    private final Long2ObjectOpenHashMap<Resident> visibleMeshes=new Long2ObjectOpenHashMap<>();
    private final ArrayList<Resident> changed=new ArrayList<>();
    private final ArrayList<Resident> receivers=new ArrayList<>();
    private int epoch;
    private static final class Resident {
        final int x,y,z;
        Object mesh;
        CasterAnimation animation;
        MovingCutouts split;
        boolean scanned;
        int layers,stamp;
        Resident(int x,int y,int z){this.x=x;this.y=y;this.z=z;}
    }
    private Object owner;
    private GlTexture atlas;
    private int materials,filter;
    int filter(){return filter;}
    private static final float[] WHITE={1,1,1,1};
    private static final float[] ZERO={0};
    static int transmission(int width,int height,int layers){
        int id=glCreateTextures(GL_TEXTURE_2D_ARRAY);
        glTextureStorage3D(id,1,GL_RGB565,width,height,layers);
        glTextureParameteri(id,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTextureParameteri(id,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTextureParameteri(id,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTextureParameteri(id,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        return id;
    }
    private void classify(net.minecraft.client.renderer.texture.TextureAtlas blocks){
        if(materials!=0)glDeleteTextures(materials);
        materials=glCreateTextures(GL_TEXTURE_2D);
        int w=atlas.getWidth(0),h=atlas.getHeight(0);
        glTextureStorage2D(materials,1,GL_R8,w,h);
        glClearTexImage(materials,0,GL_RED,GL_FLOAT,ZERO);
        for(var sprite:((top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor)blocks).mcvulkanrt$sprites()){
            var s=sprite.contents();var id=s.name();
            int kind=TerrainOptics.isStainedGlassSprite(id)?1:TerrainOptics.isGlassSprite(id)?2:
                    TerrainOptics.indexOfRefraction(id)==TerrainOptics.ICE_IOR?3:TerrainOptics.isOpaqueFluidSprite(id)?4:0;
            if(kind!=0)glClearTexSubImage(materials,0,Math.round(sprite.getU0()*w),Math.round(sprite.getV0()*h),0,
                    s.width(),s.height(),1,GL_RED,GL_FLOAT,new float[]{kind/255f});
        }
    }
    private ByteBuffer draws=direct(1<<16),positions=direct(1<<16);
    private static ByteBuffer direct(int bytes){return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());}
    private static final class Batch {
        int handle,count,offset;
        final ArrayList<it.unimi.dsi.fastutil.ints.IntArrayList> lampDraws=new ArrayList<>();
        int[] slots=new int[256];
        final ArrayList<Animated> moving=new ArrayList<>();
        void add(int x,int y,int z,int layer,int first,int n){
            if(6*count+6>slots.length)slots=java.util.Arrays.copyOf(slots,2*slots.length);
            int p=6*count++;
            slots[p]=x;slots[p+1]=y;slots[p+2]=z;slots[p+3]=layer;slots[p+4]=first;slots[p+5]=n;
        }
    }
    private record Animated(int x,int y,int z,int first,MovingCutouts.Run run){}
    private boolean animated;
    private final ArrayList<LocalFeatureCasters.Part> liveParts=new ArrayList<>();
    private int active;
    @Override public void accept(int x,int y,int z,ChunkSectionLayer layer,int handle,int first,int n,Object meshIdentity){
        long key=net.minecraft.core.SectionPos.asLong(x>>4,y>>4,z>>4);
        Resident r=visibleMeshes.get(key);
        if(r==null){r=new Resident(x,y,z);visibleMeshes.put(key,r);}
        if(r.stamp!=epoch){r.stamp=epoch;r.layers<<=16;}
        r.layers|=1<<layer.ordinal();
        if(r.mesh!=meshIdentity){
            r.mesh=meshIdentity;r.layers&=65535;r.animation=new CasterAnimation(meshIdentity);
            r.animation.changed();r.scanned=false;r.split=null;
        }
        int i=0;while(i<active&&batches.get(i).handle!=handle)i++;
        if(i==active){
            if(i==batches.size())batches.add(new Batch());
            var b=batches.get(active++);b.handle=handle;b.count=0;b.moving.clear();
        }
        var batch=batches.get(i);
        if(layer==ChunkSectionLayer.CUTOUT){
            if(!r.scanned){r.split=MovingCutouts.split(meshIdentity,n,x,y,z,r.animation);r.scanned=true;}
            if(r.split!=null){
                var nearby=r.split.moving?local.pages(x,y,z):null;
                for(var run:r.split.runs){
                    if(run.animated()||run.stalk()){
                        if(run.animated())batch.moving.add(new Animated(x-ox,y-oy,z-oz,first,run));
                        if(nearby!=null){
                            var part=new LocalFeatureCasters.Part(handle,first,run,x-ox,y-oy,z-oz,atlas.glId());
                            if(part.containedInSection(x,y,z))part.pages=nearby;
                            liveParts.add(part);
                        }
                    }
                    if(run.animated()){animated=true;continue;}
                    batch.add(x-ox,y-oy,z-oz,run.stalk()?3:1,first+4*run.start(),6*(run.end()-run.start()));
                }
            }else batch.add(x-ox,y-oy,z-oz,1,first,n);
        }else batch.add(x-ox,y-oy,z-oz,layer==ChunkSectionLayer.SOLID?0:2,first,n);
        maxIndices=Math.max(maxIndices,n);
    }
    static int lower(double x,double y){return (int)Math.floor(Math.atan2(x,y)/STEP);}
    static int origin(double x){return (int)(32*Math.floor(x/32+.5));}
    static final class Page {
        final MovingCutouts.Backing backing=new MovingCutouts.Backing();
        int knot=Integer.MIN_VALUE;
        float sx,sy,phase;
        double lastU,lastV;
        boolean wind;
        int left,bottom,right,top;
        // Only the receivers are frustum tested. All geometry projecting
        // into this rectangle remains eligible, including off-screen casters.
        boolean fit(ArrayList<Resident> receivers,int side,float density,int ox,int oy,int oz,boolean full){
            double l=side,b=side,r=0,t=0;
            for(var loc:receivers){
                double u=side*.5+((loc.x-ox+8)*sy-(loc.y-oy+8)*sx+phase)*density;
                double v=side*.5+(loc.z-oz+8)*density;
                l=Math.min(l,u);r=Math.max(r,u);b=Math.min(b,v);t=Math.max(t,v);
            }
            // Section half diagonal, model overhang, and filter support.
            int guard=(int)Math.ceil(24*density);
            int x0=Math.max(0,(int)l-guard),x1=Math.min(side,(int)r+guard);
            int y0=Math.max(0,(int)b-guard),y1=Math.min(side,(int)t+guard);
            if(receivers.isEmpty()){x0=y0=0;x1=y1=side;}
            if(!full&&x0>=left&&y0>=bottom&&x1<=right&&y1<=top)return false;
            int slack=(int)Math.ceil(16*density);
            left=Math.max(0,x0-slack);bottom=Math.max(0,y0-slack);
            right=Math.min(side,x1+slack);top=Math.min(side,y1+slack);
            return true;
        }
        void set(int k,int x,int y,float density){
            knot=k;sx=(float)Math.sin(k*STEP);sy=(float)Math.cos(k*STEP);
            // Rebase in double precision and only by integral light texels.
            double u=(x*(double)sy-y*(double)sx)*density;
            phase=(float)((u-Math.rint(u))/density);
        }
        void pack(ByteBuffer data){data.putFloat(sx).putFloat(sy).putFloat(phase).putFloat(knot&1);}
    }
    void invalidate(){for(var page:pages)page.knot=Integer.MIN_VALUE;visibleMeshes.clear();local.invalidate();}
    int texture(){return depth;}
    int lampDepth(){return dynamic.texture(local);}
    int lampFilter(){return dynamic.filter(local);}
    void capture(ByteBuffer data){
        int count=0;for(int i=0;i<active;i++)count+=batches.get(i).count;
        WorldFrameCapture.casterField(data,depth,side,count,filter,local,lampDepth(),lampFilter());
    }
    static int link(boolean layered){
        var id=Identifier.fromNamespaceAndPath("mcvulkanrt","core/caster_depth");
        var defines=new ShaderDefines(Map.of(),Set.of());
        int program=glCreateProgram();
        try{
            for(ShaderType type:ShaderType.values()){
                var variant=layered&&type==ShaderType.VERTEX?new ShaderDefines(Map.of(),Set.of("LAMP_BATCH")):defines;
                try(var shader=PrecompiledDisplayShaders.loadOpenGl(id,type,variant)){
                    glAttachShader(program,shader.getShaderId());
                }
            }
            glLinkProgram(program);
            if(glGetProgrami(program,GL_LINK_STATUS)==0)throw new IllegalStateException(glGetProgramInfoLog(program));
            return program;
        }catch(RuntimeException failure){
            glDeleteProgram(program);throw failure;
        }
    }
    private void init(){
        program=link(false);
        vao=glCreateVertexArrays();indices=glCreateBuffers();origins=glCreateBuffers();commands=glCreateBuffers();
        emptyDry=glCreateBuffers();glNamedBufferData(emptyDry,new float[24],GL_STATIC_DRAW);
        glVertexArrayElementBuffer(vao,indices);
        for(int i=0;i<4;i++){
            glEnableVertexArrayAttrib(vao,i);glVertexArrayAttribBinding(vao,i,i==3?1:0);
        }
        glVertexArrayAttribFormat(vao,0,3,GL_FLOAT,false,0);
        glVertexArrayAttribFormat(vao,1,4,GL_UNSIGNED_BYTE,true,12);
        glVertexArrayAttribFormat(vao,2,2,GL_FLOAT,false,16);
        glVertexArrayAttribFormat(vao,3,4,GL_FLOAT,false,0);
        glVertexArrayBindingDivisor(vao,1,1);
        nearest=glCreateSamplers();glSamplerParameteri(nearest,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glSamplerParameteri(nearest,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        fbo=glCreateFramebuffers();glNamedFramebufferDrawBuffer(fbo,GL_NONE);glNamedFramebufferReadBuffer(fbo,GL_NONE);
    }
    private void resize(int radius,int samples){
        int span=2*(radius+48);
        float pitch=Math.min(samples,(8192*32/span)/32f);
        int size=Math.min(8192,span*samples);
        if(depth!=0 && side==size && density==pitch)return;
        for(var page:pages)page.backing.close();
        if(depth!=0)glDeleteTextures(depth);
        if(filter!=0)glDeleteTextures(filter);
        filter=transmission(size,size,2);
        density=pitch;side=size;depth=glCreateTextures(GL_TEXTURE_2D_ARRAY);
        glTextureStorage3D(depth,1,GL_DEPTH_COMPONENT32F,side,side,2);
        glTextureParameteri(depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(depth,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glNamedFramebufferTextureLayer(fbo,GL_DEPTH_ATTACHMENT,depth,0,0);
        if(glCheckNamedFramebufferStatus(fbo,GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Caster depth target incomplete");
        invalidate();
    }
    private void collect(CameraFrame camera){
        active=0;maxIndices=0;epoch++;changed.clear();animated=false;liveParts.clear();
        receivers.clear();var view=new top.ceroxe.mcvulkanrt.renderer.CasterFrustum(camera);
        OffscreenTerrain.visitCasters(this);
        var iterator=visibleMeshes.values().iterator();
        while(iterator.hasNext()){
            Resident r=iterator.next();
            if(r.stamp!=epoch){changed.add(r);iterator.remove();continue;}
            if(view.mayHitSection(r.x,r.y,r.z,2))receivers.add(r);
            if((r.layers>>>16)!=(r.layers&65535)||r.animation.changed()&&(r.split==null||!r.split.separated))changed.add(r);
        }
        if(maxIndices>capacity){
            capacity=Math.max(maxIndices,capacity*2);
            int[] quads=new int[capacity];
            for(int i=0,j=0;i<capacity;i+=6,j+=4){
                quads[i]=j;quads[i+1]=j+1;quads[i+2]=j+2;quads[i+3]=j+2;quads[i+4]=j+3;quads[i+5]=j;
            }
            glNamedBufferData(indices,quads,GL_STATIC_DRAW);
        }
        int count=0;for(int i=0;i<active;i++)count+=batches.get(i).count+batches.get(i).moving.size();
        if(count*20>draws.capacity()){draws=direct(count*40);positions=direct(count*32);}
    }
    static void attachPage(int fbo,int z,int colour,int layer){
        glNamedFramebufferTextureLayer(fbo,GL_DEPTH_ATTACHMENT,z,0,layer);
        glNamedFramebufferTextureLayer(fbo,GL_COLOR_ATTACHMENT0,colour,0,layer);
        glNamedFramebufferDrawBuffer(fbo,GL_COLOR_ATTACHMENT0);
    }
    private void beginPage(int z,int colour,int layer,int left,int bottom,int width,int height){
        attachPage(fbo,z,colour,layer);
        glScissorIndexed(0,left,bottom,width,height);
        glDepthMask(true);glColorMaski(0,true,true,true,true);
        glClearBufferfv(GL_DEPTH,0,ZERO);glClearBufferfv(GL_COLOR,0,WHITE);
    }
    void pass(boolean transmitting){
        glDepthMask(!transmitting);
        glColorMaski(0,transmitting,transmitting,transmitting,transmitting);
        if(transmitting)glEnablei(GL_BLEND,0);else glDisablei(GL_BLEND,0);
    }
    private void draw(Page page,int left,int bottom,int right,int top){
        left=Math.max(left,page.left);bottom=Math.max(bottom,page.bottom);
        right=Math.min(right,page.right);top=Math.min(top,page.top);
        if(left>=right||bottom>=top)return;
        beginPage(depth,filter,page.knot&1,left,bottom,right-left,top-bottom);
        float scale=2*density/side;
        glProgramUniform4f(program,12,page.sy*scale,-page.sx*scale,0,page.phase*scale);
        glProgramUniform4f(program,13,0,0,scale,0);
        glProgramUniform4f(program,14,page.sx/DEPTH_SPAN,page.sy/DEPTH_SPAN,0,.5f);
        drawRegion(page,left,bottom,right,top,false);
        drawRegion(page,left,bottom,right,top,true);
    }
    private void drawRegion(Page page,int left,int bottom,int right,int top,boolean transmitting){
        pass(transmitting);
        draws.clear();positions.clear();
        for(int i=0;i<active;i++){
            Batch b=batches.get(i);b.offset=draws.position();int[] a=b.slots;
            for(int j=0;j<b.count*6;j+=6){
                if((a[j+3]==2)!=transmitting)continue;
                int x=a[j],y=a[j+1],z=a[j+2];
                float u=side*.5f+((x+8)*page.sy-(y+8)*page.sx+page.phase)*density;
                float v=side*.5f+(z+8)*density;
                if(u+15*density<left||u-15*density>right||v+11*density<bottom||v-11*density>top)continue;
                draws.putInt(a[j+5]).putInt(1).putInt(0).putInt(a[j+4]).putInt(positions.position()/16);
                positions.putFloat(x).putFloat(y).putFloat(z).putFloat(a[j+3]==3?1:a[j+3]);
            }
        }
        submit();
    }
    private void overlay(Page page){
        if(!animated)return;
        draws.clear();positions.clear();
        for(int i=0;i<active;i++){
            var batch=batches.get(i);batch.offset=draws.position();
            for(var a:batch.moving){
                if(!page.backing.mark(a.run,page,side,density,ox,oy,oz))continue;
                draws.putInt(6*(a.run.end()-a.run.start())).putInt(1).putInt(0).putInt(a.first+4*a.run.start()).putInt(positions.position()/16);
                positions.putFloat(a.x).putFloat(a.y).putFloat(a.z).putFloat(1);
            }
        }
        int layer=page.knot&1;
        page.backing.save(depth,layer,side);
        // The previous pass can be a layered lamp draw even if this sky
        // page needs no static redraw. Never inherit a layered color target.
        attachPage(fbo,depth,filter,layer);
        glScissorIndexed(0,page.left,page.bottom,page.right-page.left,page.top-page.bottom);pass(false);
        float scale=2*density/side;
        glProgramUniform4f(program,12,page.sy*scale,-page.sx*scale,0,page.phase*scale);
        glProgramUniform4f(program,13,0,0,scale,0);
        glProgramUniform4f(program,14,page.sx/DEPTH_SPAN,page.sy/DEPTH_SPAN,0,.5f);
        submit();
    }
    private void submit(){
        if(draws.position()==0)return;
        glNamedBufferData(origins,positions.flip(),GL_STREAM_DRAW);glNamedBufferData(commands,draws.flip(),GL_STREAM_DRAW);
        glVertexArrayVertexBuffer(vao,1,origins,0,16);
        for(int i=0;i<active;i++){
            Batch b=batches.get(i);
            int count=((i+1==active?draws.limit():batches.get(i+1).offset)-b.offset)/20;
            if(count==0)continue;
            glVertexArrayVertexBuffer(vao,0,b.handle,0,28);
            glMultiDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_INT,b.offset,count,20);
        }
        // The dispatcher may replace the arena before the next frame.
        glVertexArrayVertexBuffer(vao,0,0,0,28);
    }
    void support(SparseLightSource light){
        glProgramUniform4f(program,17,light.halfX(),light.halfY(),light.halfZ(),
                light.visibility()==SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1?
                        (light.visibilityRadius()>0?light.visibilityRadius():light.halfX()):0);
    }
    // Invert section membership once, in original batch order. These offsets
    // address this frame's arena only; rebuild them before every dirty pass.
    void indexLocalDraws(java.util.BitSet dirty){
        for(int i=0;i<active;i++){
            var batch=batches.get(i);var lists=batch.lampDraws;
            while(lists.size()<dirty.length())lists.add(null);
            for(int p=dirty.nextSetBit(0);p>=0;p=dirty.nextSetBit(p+1)){
                var list=lists.get(p);if(list!=null)list.clear();
            }
            int[] a=batch.slots;
            for(int j=0;j<batch.count*6;j+=6){
                if(a[j+3]==3)continue;
                var pages=local.pages(a[j]+ox,a[j+1]+oy,a[j+2]+oz);
                if(pages==null)continue;
                for(int k=0;k<pages.size();k++){
                    int p=pages.getInt(k);if(!dirty.get(p))continue;
                    var list=lists.get(p);
                    if(list==null){list=new it.unimi.dsi.fastutil.ints.IntArrayList();lists.set(p,list);}
                    list.add(j);
                }
            }
        }
    }
    void drawLocal(int texture,int slot,SparseLightSource light){
        dynamic.republished(slot);
        int size=local.faceSize();
        beginPage(texture,local.filter(),slot,0,0,3*size,2*size);
        support(light);
        float x=(float)(light.x()-ox),y=(float)(light.y()-oy),z=(float)(light.z()-oz);
        for(int iPass=0;iPass<2;iPass++){
            pass(iPass!=0);
            drawFaces(slot,size,x,y,z,iPass!=0);
        }
    }
    private void drawFaces(int slot,int size,float x,float y,float z,boolean transmitting){
        for(int face=0;face<6;face++){
            int axis=face%3,sign=face<3?1:-1;
            glViewportIndexedf(0,axis*size,face/3*size,size,size);
            glProgramUniform4f(program,16,x,y,z,face+1);
            draws.clear();positions.clear();
            for(int i=0;i<active;i++){
                Batch b=batches.get(i);b.offset=draws.position();int[] a=b.slots;
                var list=b.lampDraws.get(slot);
                if(list==null)continue;
                for(int k=0;k<list.size();k++){
                    int j=list.getInt(k);
                    if((a[j+3]==2)!=transmitting)continue;
                    int sx=a[j],sy=a[j+1],sz=a[j+2];
                    float dx=sx+8-x,dy=sy+8-y,dz=sz+8-z;
                    float far=sign*(axis==0?dx:axis==1?dy:dz)+9;
                    if(far<=0||Math.max(Math.abs(dx),Math.max(Math.abs(dy),Math.abs(dz)))>far+9)continue;
                    draws.putInt(a[j+5]).putInt(1).putInt(0).putInt(a[j+4]).putInt(positions.position()/16);
                    positions.putFloat(sx).putFloat(sy).putFloat(sz).putFloat(a[j+3]);
                }
            }
            submit();
        }
    }
    private void bind(CameraFrame camera,boolean wind){
        glUseProgram(program);glBindVertexArray(vao);glBindFramebuffer(GL_DRAW_FRAMEBUFFER,fbo);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER,commands);glViewportIndexedf(0,0,0,side,side);
        glClipControl(GL_LOWER_LEFT,GL_ZERO_TO_ONE);glDisable(GL_CULL_FACE);glDisable(GL_RASTERIZER_DISCARD);
        glDisable(GL_POLYGON_OFFSET_FILL);glEnablei(GL_SCISSOR_TEST,0);glEnable(GL_DEPTH_TEST);
        glDepthMask(true);glDepthRangeIndexed(0,0,1);glDepthFunc(GL_GREATER);
        glBindTextureUnit(0,atlas.glId());glBindSampler(0,nearest);
        glBindTextureUnit(7,materials);glBindSampler(7,nearest);
        CasterRasterState.blend(GL_FUNC_ADD,GL_FUNC_ADD,GL_ZERO,GL_SRC_COLOR,GL_ZERO,GL_SRC_ALPHA);
        if(wind){
            var frame=TerrainDiffuseReceiver.materialFrame();
            glBindBufferRange(GL_UNIFORM_BUFFER,DRY,((GlBuffer)frame.buffer()).handle(),frame.offset(),frame.length());
            glBindTextureUnit(6,((GlTexture)TerrainDiffuseReceiver.windAtlas().texture()).glId());glBindSampler(6,nearest);
        }else glBindBufferBase(GL_UNIFORM_BUFFER,DRY,emptyDry);
        glProgramUniform4f(program,15,(float)(camera.x()-ox),(float)(camera.y()-oy),(float)(camera.z()-oz),wind?1:0);
        dynamic.wind((float)(camera.x()-ox),(float)(camera.y()-oy),(float)(camera.z()-oz),wind);
        glProgramUniform4f(program,16,0,0,0,0);
        glProgramUniform1f(program,18,-10);
    }
    void prepare(CameraFrame camera,ByteBuffer data,double dx,double dy,FeatureShadowMask features,int samples){
        var client=Minecraft.getInstance();var terrain=TerrainBridge.snapshot();
        if(program==0)init();
        resize(client.options.getEffectiveRenderDistance()*16,samples);
        var blocks=BlockAtlas.get(client);var current=(GlTexture)blocks.getTexture();
        if(current!=atlas){atlas=current;classify(blocks);invalidate();}
        var delta=terrain.sceneDelta();Object scene=delta==null?terrain.sections():delta.owner();
        if(owner!=scene||Math.abs(camera.x()-ox)>32||Math.abs(camera.y()-oy)>32||Math.abs(camera.z()-oz)>32){
            owner=scene;atlas=current;ox=origin(camera.x());oy=origin(camera.y());oz=origin(camera.z());invalidate();
        }
        int lo=lower(dx,dy);float t=(float)(Math.atan2(dx,dy)/STEP-lo);
        boolean wind=TerrainDiffuseReceiver.windAtlas()!=null&&TerrainDiffuseReceiver.materialFrame()!=null;
        local.update(camera,features,8*samples);
        collect(camera);VisibleBlockAnimations.flush();
        try(var state=new CasterRasterState()){
            bind(camera,wind);
            for(int k=lo;k<=lo+1;k++){
                Page page=pages[k&1];boolean full=page.knot!=k;
                if(full)page.set(k,ox,oy,density);
                full=page.fit(receivers,side,density,ox,oy,oz,full);
                page.backing.restore(depth,k&1,side,full);
                double u=side*.5+((camera.x()-ox)*page.sy-(camera.y()-oy)*page.sx+page.phase)*density;
                double v=side*.5+(camera.z()-oz)*density;
                int left=side,bottom=side,right=0,top=0;
                if(wind||page.wind){
                    double prevU=page.wind?page.lastU:u,prevV=page.wind?page.lastV:v;
                    left=(int)Math.floor(Math.min(prevU,u)-30*density);bottom=(int)Math.floor(Math.min(prevV,v)-30*density);
                    right=(int)Math.ceil(Math.max(prevU,u)+30*density);top=(int)Math.ceil(Math.max(prevV,v)+30*density);
                }
                if(full){left=bottom=0;right=top=side;}
                else if(changed.size()<=12){
                    for(var loc:changed){
                        float x=side*.5f+((loc.x-ox+8)*page.sy-(loc.y-oy+8)*page.sx+page.phase)*density;
                        float z=side*.5f+(loc.z-oz+8)*density;
                        if(x-15*density>=left&&x+15*density<=right&&z-11*density>=bottom&&z+11*density<=top)continue;
                        draw(page,Math.max(0,(int)Math.floor(x-15*density)),Math.max(0,(int)Math.floor(z-11*density)),
                                Math.min(side,(int)Math.ceil(x+15*density)),Math.min(side,(int)Math.ceil(z+11*density)));
                    }
                }else {
                    for(var loc:changed){
                        float x=side*.5f+((loc.x-ox+8)*page.sy-(loc.y-oy+8)*page.sx+page.phase)*density;
                        float z=side*.5f+(loc.z-oz+8)*density;
                        left=Math.min(left,(int)Math.floor(x-15*density));bottom=Math.min(bottom,(int)Math.floor(z-11*density));
                        right=Math.max(right,(int)Math.ceil(x+15*density));top=Math.max(top,(int)Math.ceil(z+11*density));
                    }
                }
                draw(page,Math.max(0,left),Math.max(0,bottom),Math.min(side,right),Math.min(side,top));
                overlay(page);
                page.lastU=u;page.lastV=v;page.wind=wind;
            }
            if(!changed.isEmpty())for(var loc:changed)local.changed(loc.x,loc.y,loc.z);
            local.rasterize(this);
            if(features!=null)liveParts.addAll(features.parts);
            dynamic.project(liveParts,this,vao,fbo,program,ox,oy,oz);
            liveParts.clear();
        }
        pages[lo&1].pack(data);pages[(lo+1)&1].pack(data);
        data.putFloat((float)(camera.x()-ox)).putFloat((float)(camera.y()-oy)).putFloat((float)(camera.z()-oz)).putFloat(t);
        data.putFloat(density).putFloat(side*.5f).putFloat(DEPTH_SPAN).putFloat(1);
    }
    @Override public void close(){
        dynamic.close();local.close();changed.clear();receivers.clear();liveParts.clear();
        for(var page:pages)page.backing.close();
        if(materials!=0)glDeleteTextures(materials);if(filter!=0)glDeleteTextures(filter);materials=filter=0;
        if(depth!=0)glDeleteTextures(depth);if(fbo!=0)glDeleteFramebuffers(fbo);
        if(vao!=0)glDeleteVertexArrays(vao);if(program!=0)glDeleteProgram(program);
        if(nearest!=0)glDeleteSamplers(nearest);
        for(int id:new int[]{origins,commands,indices,emptyDry})if(id!=0)glDeleteBuffers(id);
        atlas=null;owner=null;depth=fbo=vao=indices=origins=commands=program=nearest=capacity=emptyDry=0;invalidate();
    }
}
