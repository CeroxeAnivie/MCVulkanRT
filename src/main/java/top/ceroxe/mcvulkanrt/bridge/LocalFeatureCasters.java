package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import net.minecraft.client.Minecraft;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import static org.lwjgl.opengl.GL45C.*;

/** Restore changed runs of the static projections before drawing current casters. */
final class LocalFeatureCasters implements AutoCloseable {
    static final class RestorePages {
        private final BitSet dirty=new BitSet();
        void allocate(int size){dirty.clear();dirty.set(0,size);}
        void write(int page){dirty.set(page);}
        int next(int from,int limit){int i=dirty.nextSetBit(from);return i<limit?i:-1;}
        int end(int from,int limit){return Math.min(limit,dirty.nextClearBit(from));}
        // Layers above the active high-water mark may be reused later.
        void restored(int limit){dirty.clear(0,limit);}
    }
    private final RestorePages depths=new RestorePages(),colours=new RestorePages();
    void republished(int page){depths.write(page);colours.write(page);}
    static final class Part {
        final FeatureGeometry.Part part;
        final AffineTransform pose;
        final double[] box;
        IntList pages;
        // null requests an exhaustive scan, an empty bucket proves no support.
        // A reused entity part must query the current frame's page assignment.
        IntList candidates(LocalCasterField field){
            if(pages!=null)return pages;
            int x=(int)Math.floor((box[0]+box[3])*.5)&~15;
            int y=(int)Math.floor((box[1]+box[4])*.5)&~15;
            int z=(int)Math.floor((box[2]+box[5])*.5)&~15;
            if(!containedInSection(x,y,z))return null;
            var bucket=field.pages(x,y,z);
            return bucket==null?IntList.of():bucket;
        }
        boolean containedInSection(int x,int y,int z){
            return box[0]>=x-1 && box[1]>=y-1 && box[2]>=z-1 && box[3]<=x+17 && box[4]<=y+17 && box[5]<=z+17;
        }
        int first,count,texture,faces,handle,x,y,z;
        float mode;
        Part(FeatureGeometry.Part part,AffineTransform pose,double[] box){
            this.part=part;this.pose=pose;this.box=box.clone();
        }
        Part(int handle,int first,MovingCutouts.Run run,int x,int y,int z,int atlas){
            part=null;pose=null;box=run.bounds();this.handle=handle;this.first=first+4*run.start();
            count=6*(run.end()-run.start());texture=atlas;mode=1;this.x=x;this.y=y;this.z=z;
        }
        int faces(SparseLightSource source){
            double x=(box[0]+box[3])*.5-source.x(),y=(box[1]+box[4])*.5-source.y(),z=(box[2]+box[5])*.5-source.z();
            double a=(box[3]-box[0])*.5,b=(box[4]-box[1])*.5,c=(box[5]-box[2])*.5;
            double dx=Math.abs(x)-a,dy=Math.abs(y)-b,dz=Math.abs(z)-c;
            if(Math.max(0,dx-source.halfX())+Math.max(0,dy-source.halfY())+Math.max(0,dz-source.halfZ())>source.range())return 0;
            double edge=Math.max(.125,Math.max(dx,Math.max(dy,dz)));
            return (x+a>=edge?1:0)|(y+b>=edge?2:0)|(z+c>=edge?4:0)|
                    (a-x>=edge?8:0)|(b-y>=edge?16:0)|(c-z>=edge?32:0);
        }
    }
    private static final int STRIDE=28;
    private int edge;
    private final ArrayList<Part> draws=new ArrayList<>();
    private ByteBuffer vertices=direct(65536);
    private ByteBuffer instances=direct(65536);
    private int[] ranges=new int[1024],hits=new int[0],masks=new int[0];
    private int layered,instanceBuffer;
    private float cameraX,cameraY,cameraZ,wind;
    void wind(float x,float y,float z,boolean enabled){cameraX=x;cameraY=y;cameraZ=z;wind=enabled?1:0;}
    private int capacity,depth,filter,buffer;
    private boolean overlay,tinted;
    int texture(LocalCasterField local){return overlay?depth:local.texture();}
    int filter(LocalCasterField local){return tinted?filter:local.filter();}
    private static ByteBuffer direct(int bytes){return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());}
    private void restore(int from,int to,int layers,RestorePages pages){
        for(int p=pages.next(0,layers);p>=0;){
            int end=pages.end(p,layers);
            glCopyImageSubData(from,GL_TEXTURE_2D_ARRAY,0,0,0,p,to,GL_TEXTURE_2D_ARRAY,0,0,0,p,3*edge,2*edge,end-p);
            p=pages.next(end,layers);
        }
        pages.restored(layers);
    }
    private void reserve(int layers,int faceSize){
        if(layers>capacity||edge!=faceSize){
            edge=faceSize;
            if(depth!=0)glDeleteTextures(depth);
            if(filter!=0){glDeleteTextures(filter);filter=0;}
            capacity=Integer.highestOneBit(Math.max(1,layers-1))*2;depth=glCreateTextures(GL_TEXTURE_2D_ARRAY);
            glTextureStorage3D(depth,1,GL_DEPTH_COMPONENT16,3*edge,2*edge,capacity);
            depths.allocate(capacity);
            glTextureParameteri(depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(depth,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        }
        if(tinted&&filter==0){filter=DirectionalCasterField.transmission(3*edge,2*edge,capacity);colours.allocate(capacity);}
    }
    private void append(Part item,int ox,int oy,int oz){
        var mesh=item.part.vertices();var pose=item.pose;var mat=item.part.material();
        int[] ids=mesh.indices();var p=mesh.positions();var uv=mesh.uv();var colours=mesh.colors();
        int length=ids.length*STRIDE;
        if(vertices.remaining()<length){
            var grown=direct(Math.max(vertices.capacity()*2,vertices.position()+length));
            grown.put(vertices.flip());vertices=grown;
        }
        item.texture=0;
        if(mat.texture()!=null&&uv.length!=0&&Minecraft.getInstance().getTextureManager().getTexture(mat.texture()).getTexture() instanceof GlTexture tex&&!tex.isClosed())item.texture=tex.glId();
        var surface=mat.surface();
        item.mode=surface.mode()==MaterialAsset.BlendMode.OPAQUE?0:surface.mode()==MaterialAsset.BlendMode.TRANSLUCENT?5:3+surface.cutoff();
        if(item.texture==0&&item.mode!=0)item.mode=-item.mode;
        boolean textureOnly=surface.testSource()==MaterialAsset.AlphaTestSource.COLOR_TEXTURE;
        item.first=vertices.position()/STRIDE;item.count=ids.length;
        for(int i:ids){
            float x=p[3*i],y=p[3*i+1],z=p[3*i+2];
            vertices.putFloat(pose.element(0)*x+pose.element(1)*y+pose.element(2)*z+(pose.element(3)-ox));
            vertices.putFloat(pose.element(4)*x+pose.element(5)*y+pose.element(6)*z+(pose.element(7)-oy));
            vertices.putFloat(pose.element(8)*x+pose.element(9)*y+pose.element(10)*z+(pose.element(11)-oz));
            vertices.putInt(textureOnly||colours.length==0?-1:colours[i]);
            vertices.putFloat(uv.length==0?0:uv[2*i]).putFloat(uv.length==0?0:uv[2*i+1]).putInt(0);
        }
    }
    void project(ArrayList<Part> parts,DirectionalCasterField terrain,int vao,int fbo,int program,int ox,int oy,int oz){
        var local=terrain.local;
        overlay=tinted=false;
        if(parts.isEmpty()||local.lights().isEmpty())return;
        vertices.clear();
        boolean instanced=org.lwjgl.opengl.GL.getCapabilities().GL_ARB_shader_viewport_layer_array;
        if(instanced){
            pack(parts,local,ox,oy,oz);
            if(instances.position()==0)return;
        }else{
            for(var part:parts){
                if(part.handle!=0)continue;
                append(part,ox,oy,oz);tinted|=Math.abs(part.mode)==5;
            }
        }
        int layers=local.layers();overlay=true;
        reserve(layers,local.faceSize());
        restore(local.texture(),depth,layers,depths);
        if(tinted)restore(local.filter(),filter,layers,colours);
        else {
            glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,0,0);
            glNamedFramebufferDrawBuffer(fbo,GL_NONE);
        }
        if(buffer==0)buffer=glCreateBuffers();
        if(vertices.position()!=0)glNamedBufferData(buffer,vertices.flip(),GL_STREAM_DRAW);
        glDisableVertexArrayAttrib(vao,3);
        glScissorIndexed(0,0,0,3*edge,2*edge);
        if(instanced){
            batch(parts,terrain,vao,fbo);
        }else separate(parts,terrain,vao,fbo,program,ox,oy,oz);
        glEnableVertexArrayAttrib(vao,3);glVertexArrayVertexBuffer(vao,0,0,0,STRIDE);
    }
    // Do not hash light records inside the part/face loops. Each allocated
    // page has one owner; only its intersecting faces need instance data.
    static int packPart(Part part,LocalCasterField field,int[] hits,int[] masks){
        int count=0;
        var pages=part.candidates(field);
        for(int i=0,n=pages==null?field.activeCount():pages.size();i<n;i++){
            int page=pages==null?field.pageAt(i):pages.getInt(i);
            int mask=part.faces(field.owner(page));
            if(mask==0)continue;
            hits[count]=page;
            masks[count++]=mask;
        }
        return count;
    }
    // One instance per intersecting (part, light, face). Six viewports are
    // issued serially, but each draw writes every affected layer at once.
    private final BitSet writtenDepth=new BitSet(),writtenColour=new BitSet();
    private void pack(ArrayList<Part> parts,LocalCasterField local,int ox,int oy,int oz){
        writtenDepth.clear();writtenColour.clear();
        if(masks.length<local.layers()){
            hits=new int[local.layers()];masks=new int[hits.length];
        }
        if(ranges.length<7*parts.size())ranges=new int[14*parts.size()];
        instances.clear();
        for(int index=0;index<parts.size();index++){
            var part=parts.get(index);
            int count=packPart(part,local,hits,masks);
            if(count==0){
                java.util.Arrays.fill(ranges,index*7,index*7+7,instances.position()/32);
                continue;
            }
            if(part.handle==0)append(part,ox,oy,oz);
            boolean translucent=Math.abs(part.mode)==5;
            tinted|=translucent;
            var written=translucent?writtenColour:writtenDepth;
            for(int i=0;i<count;i++)written.set(hits[i]);
            for(int face=0;face<6;face++){
                ranges[index*7+face]=instances.position()/32;
                for(int i=0;i<count;i++){
                    if((masks[i]&(1<<face))==0)continue;
                    int slot=hits[i];var l=local.owner(slot);
                    if(instances.remaining()<32){
                        var grown=direct(instances.capacity()*2);grown.put(instances.flip());instances=grown;
                    }
                    instances.putFloat((float)(l.x()-ox)).putFloat((float)(l.y()-oy)).putFloat((float)(l.z()-oz)).putFloat(slot);
                    float radius=l.visibility()==SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1?
                            (l.visibilityRadius()>0?l.visibilityRadius():l.halfX()):0;
                    instances.putFloat(l.halfX()).putFloat(l.halfY()).putFloat(l.halfZ()).putFloat(radius);
                }
            }
            ranges[index*7+6]=instances.position()/32;
        }
    }
    private void batch(ArrayList<Part> parts,DirectionalCasterField terrain,int vao,int fbo){
        depths.dirty.or(writtenDepth);colours.dirty.or(writtenColour);
        if(layered==0){
            layered=DirectionalCasterField.link(true);instanceBuffer=glCreateBuffers();
            for(int i=4;i<=5;i++){
                glVertexArrayAttribFormat(vao,i,4,GL_FLOAT,false,(i-4)*16);
                glVertexArrayAttribBinding(vao,i,2);
            }
            glVertexArrayBindingDivisor(vao,2,1);
        }
        glNamedBufferData(instanceBuffer,instances.flip(),GL_STREAM_DRAW);
        glVertexArrayVertexBuffer(vao,2,instanceBuffer,0,32);
        glEnableVertexArrayAttrib(vao,4);glEnableVertexArrayAttrib(vao,5);
        glNamedFramebufferTexture(fbo,GL_DEPTH_ATTACHMENT,depth,0);
        if(tinted){glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,filter,0);glNamedFramebufferDrawBuffer(fbo,GL_COLOR_ATTACHMENT0);}
        glUseProgram(layered);glProgramUniform4f(layered,15,cameraX,cameraY,cameraZ,wind);
        int bound=-1,sampler=-1;float mode=-10;
        for(int pass=0;pass<=(tinted?1:0);pass++){
            terrain.pass(pass==1);
            for(int face=0;face<6;face++){
                glViewportIndexedf(0,(face%3)*edge,face/3*edge,edge,edge);
                glProgramUniform4f(layered,16,0,0,0,face+1);
                for(int index=0;index<parts.size();index++){
                    int at=index*7+face,start=ranges[at],n=ranges[at+1]-start;
                    if(n==0)continue;
                    var p=parts.get(index);if((Math.abs(p.mode)==5)!=(pass==1))continue;
                    if(p.texture!=0&&sampler!=p.texture)glBindTextureUnit(0,sampler=p.texture);
                    int handle=p.handle==0?buffer:p.handle;
                    if(bound!=handle)glVertexArrayVertexBuffer(vao,0,bound=handle,0,STRIDE);
                    if(mode!=p.mode)glProgramUniform1f(layered,18,mode=p.mode);
                    if(p.handle==0)glDrawArraysInstancedBaseInstance(GL_TRIANGLES,p.first,p.count,n,start);
                    else {
                        glProgramUniform3f(layered,19,p.x,p.y,p.z);
                        glDrawElementsInstancedBaseVertexBaseInstance(GL_TRIANGLES,p.count,GL_UNSIGNED_INT,0L,n,p.first,start);
                    }
                }
            }
        }
        glDisableVertexArrayAttrib(vao,4);glDisableVertexArrayAttrib(vao,5);
    }
    private void separate(ArrayList<Part> parts,DirectionalCasterField terrain,int vao,int fbo,int program,int ox,int oy,int oz){
        var local=terrain.local;
        int bound=-1,sampler=-1;float mode=-10;
        terrain.pass(false);
        for(int i=0,n=local.activeCount();i<n;i++){
            int slot=local.pageAt(i);
            var l=local.owner(slot);
            draws.clear();int faces=0;
            boolean translucent=false;
            for(var part:parts)if(part.count>0&&(part.faces=part.faces(l))!=0){draws.add(part);faces|=part.faces;translucent|=Math.abs(part.mode)==5;}
            if(faces==0)continue;
            depths.write(slot);if(translucent)colours.write(slot);
            glNamedFramebufferTextureLayer(fbo,GL_DEPTH_ATTACHMENT,depth,0,slot);
            if(tinted){glNamedFramebufferTextureLayer(fbo,GL_COLOR_ATTACHMENT0,filter,0,slot);glNamedFramebufferDrawBuffer(fbo,GL_COLOR_ATTACHMENT0);}
            terrain.support(l);
            for(int face=0;face<6;face++)if((faces&(1<<face))!=0){
                glViewportIndexedf(0,(face%3)*edge,face/3*edge,edge,edge);
                glProgramUniform4f(program,16,(float)(l.x()-ox),(float)(l.y()-oy),(float)(l.z()-oz),face+1);
                for(int pass=0;pass<=(translucent?1:0);pass++){
                    if(tinted)terrain.pass(pass==1);
                    for(var p:draws)if((p.faces&(1<<face))!=0&&(Math.abs(p.mode)==5)==(pass==1)){
                        if(p.texture!=0&&sampler!=p.texture)glBindTextureUnit(0,sampler=p.texture);
                        int handle=p.handle==0?buffer:p.handle;
                        if(bound!=handle)glVertexArrayVertexBuffer(vao,0,bound=handle,0,STRIDE);
                        if(mode!=p.mode)glProgramUniform1f(program,18,mode=p.mode);
                        if(p.handle==0)glDrawArrays(GL_TRIANGLES,p.first,p.count);
                        else {
                            glProgramUniform3f(program,19,p.x,p.y,p.z);
                            glDrawElementsBaseVertex(GL_TRIANGLES,p.count,GL_UNSIGNED_INT,0,p.first);
                        }
                    }
                }
            }
        }
        draws.clear();
    }
    @Override public void close(){
        if(depth!=0)glDeleteTextures(depth);if(filter!=0)glDeleteTextures(filter);
        if(buffer!=0)glDeleteBuffers(buffer);
        if(instanceBuffer!=0)glDeleteBuffers(instanceBuffer);
        if(layered!=0)glDeleteProgram(layered);
        instanceBuffer=layered=0;
        depth=filter=buffer=capacity=0;draws.clear();overlay=tinted=false;
    }
}
