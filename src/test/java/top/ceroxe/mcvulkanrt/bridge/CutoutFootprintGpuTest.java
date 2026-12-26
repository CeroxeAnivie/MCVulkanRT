package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class CutoutFootprintGpuTest {
    private static int coverageProgram(String vertex,String fragment,Map<String,String> values){
        int program=glCreateProgram();
        var defines=new ShaderDefines(values,Set.of("CUTOUT_LAYERS"));
        for(var stage:ShaderType.values()){
            var id=Identifier.fromNamespaceAndPath("mcvulkanrt","core/"+(stage==ShaderType.VERTEX?vertex:fragment));
            try(var shader=PrecompiledDisplayShaders.loadOpenGl(id,stage,defines)){glAttachShader(program,shader.getShaderId());}
        }
        glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
        return program;
    }
    private static int layerBuffer(int slot,int... data){
        int id=glCreateBuffers();glNamedBufferData(id,data,GL_DYNAMIC_DRAW);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,id);return id;
    }
    private enum Pressure { LAST_SLOT, CHAIN, NEIGHBOUR, TIE, FULL_TIE, FULL_DEPTH }
    private static void overflowOrder(int raster,int resolve,int heads,int pool,int atlas,int buffer,int solid,int depth){
        // A blue background, green sheets and a red foreground. Exercise one
        // slot, a saturated chain, two independent banks and a coplanar tie.
        int[] outputs=new int[3];
        for(int i=0;i<3;i++)outputs[i]=glGetFramebufferAttachmentParameteri(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0+i,GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        int[] inputs=new int[3];
        for(int i=0;i<3;i++)inputs[i]=plane(null,17,1,0,0,0,0);
        int depthInput=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(depthInput,1,GL_DEPTH_COMPONENT32F,17,1);
        glTextureParameteri(depthInput,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(depthInput,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        int light=texture(null,1,1,1,1,1);
        int records=layerBuffer(7,new int[17*CutoutLayers.SPILL_WORDS]);
        glEnable(GL_DEPTH_TEST);glEnable(GL_SCISSOR_TEST);glScissor(8,0,1,1);
        for(Pressure scenario:Pressure.values())for(float frontAlpha:new float[]{.75f,.25f}){
            boolean neighbour=scenario==Pressure.NEIGHBOUR;
            boolean coplanar=scenario==Pressure.TIE || scenario==Pressure.FULL_TIE;
            boolean full=scenario==Pressure.FULL_TIE || scenario==Pressure.FULL_DEPTH;
            int layers=scenario==Pressure.CHAIN?97:neighbour?3:2;
            int capacity=neighbour?2:layers==2?1:128;
            glNamedBufferData(pool,6L*4*capacity,GL_DYNAMIC_DRAW);
            float[] prior=null;
            for(boolean reverse:new boolean[]{false,true}){
                glUseProgram(raster);glDepthFunc(GL_GEQUAL);glBindTextureUnit(DisplayShaderLayout.samplerSlot("DepthSampler"),solid);
                glBindTextureUnit(DisplayShaderLayout.samplerSlot("Sampler2"),light);
                glClearTexImage(solid,0,GL_RGBA,GL_FLOAT,new float[]{.1f,0,0,0});
                glClearTexImage(depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{.1f});
                glClearTexImage(outputs[0],0,GL_RGBA,GL_FLOAT,new float[]{0,0,1,1});
                for(int i=1;i<3;i++)glClearTexImage(outputs[i],0,GL_RGBA,GL_FLOAT,new float[4]);
                int[] state=new int[4+17+2+(neighbour?2:0)];state[0]=17;state[1]=1;
                if(full){
                    // A different pixel has taken the last slot. Both sheets
                    // now have to arbitrate without a single linked fragment.
                    state[2]=1;state[4]=0x1000001;state[21]=1;
                    glNamedBufferSubData(pool,0,new int[]{0,Float.floatToIntBits(.4f),0x800000ff,0,0,0});
                }
                glNamedBufferData(heads,state,GL_DYNAMIC_DRAW);
                for(int i=0;i<layers;i++){
                    int n=reverse?layers-i-1:i;
                    glScissor(neighbour && n==2?9:8,0,1,1);
                    boolean front=n==0;float z=front?(coplanar?0:.5f):(1-n)/256.f;
                    glVertexAttrib4f(1,1,1,1,front?frontAlpha:.75f);glVertexAttribI2i(3,front?48:112,240);
                    glClearTexImage(atlas,0,GL_RGBA,GL_FLOAT,new float[]{front?1:0,front?0:1,0,1});
                    glNamedBufferData(buffer,new float[]{-1,-1,z,0,0,3,-1,z,1,0,-1,3,z,0,1},GL_STREAM_DRAW);
                    glDrawArrays(GL_TRIANGLES,0,3);glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
                }
                glGetNamedBufferSubData(heads,0,state);
                if(neighbour){
                    assertEquals(0,state[2],"banked draws must not serialize on the single-pool counter");
                    assertEquals(2,state[23]);assertEquals(1,state[24]);
                }else assertEquals(Math.min(96,layers),state[2]);
                assertEquals(1,state[3],"overflow is a sticky flag");
                if(full){assertEquals(97<<24,state[12]);assertEquals(3,state[21]);}
                if(layers==97)assertEquals(97,state[12]>>>24,"one exhausted chain must not invalidate its neighbours");
                for(int i=0;i<3;i++){
                    glCopyImageSubData(outputs[i],GL_TEXTURE_2D,0,0,0,0,inputs[i],GL_TEXTURE_2D,0,0,0,0,17,1,1);
                    glBindTextureUnit(DisplayShaderLayout.samplerSlot(new String[]{"NativeSampler","ReceiverMaterialSampler","ReceiverMotionSampler"}[i]),inputs[i]);
                }
                glCopyImageSubData(depth,GL_TEXTURE_2D,0,0,0,0,depthInput,GL_TEXTURE_2D,0,0,0,0,17,1,1);
                glBindTextureUnit(DisplayShaderLayout.samplerSlot("DepthSampler"),depthInput);
                glScissor(8,0,2,1);glUseProgram(resolve);glDepthFunc(GL_ALWAYS);glDrawArrays(GL_TRIANGLES,0,12);
                if(neighbour){
                    glReadBuffer(GL_COLOR_ATTACHMENT0);float[] adjacent=new float[4];glReadPixels(9,0,1,1,GL_RGBA,GL_FLOAT,adjacent);
                    assertArrayEquals(new float[]{0,.8803f,.538f,1},adjacent,.003f,"an independent ray retains its green sheet and blue background");
                }
                float[] result=new float[13];
                for(int i=0;i<3;i++){
                    glReadBuffer(GL_COLOR_ATTACHMENT0+i);float[] rgba=new float[4];glReadPixels(8,0,1,1,GL_RGBA,GL_FLOAT,rgba);
                    System.arraycopy(rgba,0,result,4*i,4);
                }
                float[] z=new float[1];glReadPixels(8,0,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,z);result[12]=z[0];
                boolean red=frontAlpha>=.5 && !coplanar;
                assertEquals(GL_NO_ERROR,glGetError());assertEquals(red?.75f:.5f,result[12],1.e-6f);
                assertEquals(1,result[red?4:5],.001);
                assertTrue(result[11]<0,"negative packed UV2 marks alpha fallback");
                int levels=Float.floatToFloat16(-result[11])-0x400;
                assertEquals(red?3:7,(levels&127)/8f,.001);
                assertEquals(15,(levels>>>7)/8f,.001,"fallback preserves sky light");
                glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
                int[] cleared=new int[17*CutoutLayers.SPILL_WORDS];glGetNamedBufferSubData(records,0,cleared);
                assertArrayEquals(new int[cleared.length],cleared,"no recovered spill may survive the frame");
                if(prior!=null)assertArrayEquals(prior,result,.001f,"pool exhaustion cannot select coverage by allocation order");
                prior=result;
            }
        }
        glReadBuffer(GL_COLOR_ATTACHMENT0);
    }
    @Test void fractionalCrossingsRespectDepthAndSurviveLossOfTheLightFrame(){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(17,1,"Coverage",0,0);assertNotEquals(0,window);
        try{
            GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
            if(!RenderSystem.isOnRenderThread())RenderSystem.initRenderThread();
            int resolve=coverageProgram("cutout_tiles","cutout_recover",Map.of());
            int raster=coverageProgram("terrain_diffuse_receiver","terrain_diffuse_receiver",Map.of("ALPHA_CUTOUT","0.5"));
            glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            for(int i=0;i<3;i++)glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0+i,GL_TEXTURE_2D,plane(null,17,1,0,0,0,0),0);
            int depth=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(depth,1,GL_DEPTH_COMPONENT32F,17,1);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,depth,0);
            glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1,GL_COLOR_ATTACHMENT2});glViewport(0,0,17,1);
            int[] map=new int[4+17+2];map[0]=17;map[1]=1;
            int heads=layerBuffer(4,map),pool=layerBuffer(5,new int[6*32]);
            layerBuffer(7,new int[17*CutoutLayers.SPILL_WORDS]);
            // Deliberately hostile transparent RGB must not bleed onto the stem.
            int atlas=plane("Sampler0",4,1,0,1,1,0);put(atlas,1,0,1,0,0,1);
            texture("Sampler2",1,1,1,1,1);
            int solid=plane("DepthSampler",17,1,0,0,0,0);
            for(String block:new String[]{"Fog","Globals","Projection","ChunkSection"}){
                float[] data=new float[128];
                if(block.equals("Projection")||block.equals("ChunkSection"))for(int i=0;i<4;i++)data[5*i]=1;
                if(block.equals("ChunkSection")){data[16]=1;data[18]=Float.intBitsToFloat(4);data[19]=Float.intBitsToFloat(1);}
                if(block.equals("Fog")){data[4]=data[6]=100;data[5]=data[7]=200;}
                int id=glCreateBuffers();glNamedBufferData(id,data,GL_STATIC_DRAW);
                glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf(block),id);
            }
            int buffer=glCreateBuffers();glBindBuffer(GL_ARRAY_BUFFER,buffer);
            glEnableVertexAttribArray(0);glEnableVertexAttribArray(2);
            glVertexAttribPointer(0,3,GL_FLOAT,false,20,0L);glVertexAttribPointer(2,2,GL_FLOAT,false,20,12L);
            glVertexAttrib4f(1,1,1,1,1);glVertexAttribI2i(3,0,240);
            glUseProgram(raster);glEnable(GL_SCISSOR_TEST);glScissor(8,0,1,1);
            for(int phase=1;phase<8;phase++){
                glNamedBufferSubData(heads,0,map);
                float x=(.5f+phase/8f)/4f;
                glNamedBufferData(buffer,new float[]{-1,-1,0,x-2.125f,0,3,-1,0,x+6.375f,0,-1,3,0,x-2.125f,2},GL_STREAM_DRAW);
                glDrawArrays(GL_TRIANGLES,0,3);glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
                int[] state=new int[map.length],node=new int[6];glGetNamedBufferSubData(heads,0,state);glGetNamedBufferSubData(pool,0,node);
                assertEquals(1,state[2]);assertEquals(0x1000001,state[12]);assertEquals(1,state[21]);assertEquals(0,state[22]);
                assertEquals(255,node[2]&0xffffff);assertEquals(phase/8.,(node[2]>>>24)/255.,.002);
            }
            // A single spare pool slot: occluded layers cannot starve a
            // foreground edge, even at exactly the reverse-Z solid depth.
            int[] last=new int[6];glGetNamedBufferSubData(pool,0,last);
            float hit=Float.intBitsToFloat(last[1]);assertTrue(hit>0 && hit<1);
            glNamedBufferSubData(heads,0,map);glNamedBufferSubData(heads,8,new int[]{31});
            for(float barrier:new float[]{Math.nextUp(hit),hit,Math.nextDown(hit)}){
                put(solid,8,0,barrier,0,0,0);
                glDrawArrays(GL_TRIANGLES,0,3);glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
                int[] result=new int[map.length];glGetNamedBufferSubData(heads,0,result);
                boolean visible=barrier<hit;
                assertEquals(visible?32:31,result[2],"only strict foreground can allocate a fractional layer");
                assertEquals(0,result[3]);assertEquals(visible?0x1000020:0,result[12]);assertEquals(visible?1:0,result[21]);
            }
            glNamedBufferSubData(heads,8,new int[]{32});glDrawArrays(GL_TRIANGLES,0,3);glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            int[] counters=new int[4];glGetNamedBufferSubData(heads,0,counters);assertEquals(1,counters[3]);
            // A diagonal sheet spans a horizontal derivative pair. The left
            // lane's filtered gap still tags the right even when the left is
            // hidden. Its point lookup lands in the red texel but the footprint
            // averages less than half coverage. Keep the paired lane alive.
            glScissor(8,0,2,1);
            // Left: point alpha .8, filtered .8*(.75+.02)/1.5 < .5.
            // Right: point alpha zero, filtered .8*(2.52+.75-3)/1.5 > 0.
            float u=1.02f/4,du=1.5f/4;
            glVertexAttrib4f(1,1,1,1,.8f);put(atlas,3,0,1,0,0,1);
            glNamedBufferData(buffer,new float[]{-1,-1,-1,u-8.5f*du,0,3,-1,3,u+25.5f*du,0,-1,3,-1,u-8.5f*du,2},GL_STREAM_DRAW);
            int[] witnessed=new int[6];
            for(boolean hidden:new boolean[]{false,true}){
                put(solid,8,0,hidden?1:0,0,0,0);glNamedBufferSubData(heads,0,map);
                glDrawArrays(GL_TRIANGLES,0,3);glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
                int[] state=new int[map.length];glGetNamedBufferSubData(heads,0,state);
                assertEquals(hidden?1:2,state[2]);int right=state[13]&0xffffff;assertTrue(right!=0);
                int[] current=new int[6];glGetNamedBufferSubData(pool,(right-1L)*24,current);
                assertEquals(0x4000,current[4]&0xffff,"gap marker survives hidden partner");
                if(!hidden)witnessed=current;else assertArrayEquals(witnessed,current);
            }
            glDisable(GL_SCISSOR_TEST);glEnable(GL_DEPTH_TEST);glDepthFunc(GL_ALWAYS);glUseProgram(resolve);
            plane("NativeSampler",17,1,0,0,1,1);plane("DepthSampler",17,1,.3f,0,0,0);
            for(String key:new String[]{"ReceiverMaterialSampler","ReceiverMotionSampler"})plane(key,17,1,0,0,0,0);
            map[4+16]=1;map[22]=1;map[2]=3;glNamedBufferSubData(heads,0,map);
            for(boolean reverse:new boolean[]{false,true}){
                int red=0x400000ff,green=0x8000ff00;
                glNamedBufferSubData(heads,80,new int[]{0x3000000|(reverse?2:1)});
                glNamedBufferSubData(pool,0,new int[]{reverse?3:2,Float.floatToIntBits(reverse?.4f:.7f),reverse?green:red,0,0,0,
                        reverse?1:3,Float.floatToIntBits(reverse?.7f:.4f),reverse?red:green,0,0,0,
                        0,Float.floatToIntBits(.2f),-1,0,0,0});
                glDrawArrays(GL_TRIANGLES,0,12);float[] pixel=new float[4];glReadPixels(16,0,1,1,GL_RGBA,GL_FLOAT,pixel);
                assertArrayEquals(new float[]{.538f,.647f,.644f,1},pixel,.003f);
                glReadPixels(16,0,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,pixel);assertEquals(.4f,pixel[0],1.e-6);
            }
            // Coplanar duplicates with identical RGBA must also resolve the same
            // material and motion, regardless of atomic append order.
            float[] prior=null;
            int z=Float.floatToIntBits(.7f),colour=0x800000ff;
            for(boolean reverse:new boolean[]{false,true}){
                glNamedBufferSubData(heads,80,new int[]{0x2000000|(reverse?1:2)});
                glNamedBufferSubData(pool,0,new int[]{reverse?2:0,z,colour,reverse?255:127,reverse?0x3c00:0x4000,0,
                        reverse?0:1,z,colour,reverse?127:255,reverse?0x4000:0x3c00,0});
                glDrawArrays(GL_TRIANGLES,0,12);
                float[] owner=new float[3];
                for(int i=0;i<3;i++){
                    glReadBuffer(GL_COLOR_ATTACHMENT0+i);float[] value=new float[4];
                    glReadPixels(16,0,1,1,GL_RGBA,GL_FLOAT,value);owner[i]=value[0];
                }
                assertEquals(.7366,owner[0],.003,"coplanar coverage counted once");
                assertEquals(1,owner[1],.001,"larger packed material owns the tie");
                assertEquals(1,owner[2],.001,"motion must come from the same node");
                if(prior!=null)assertArrayEquals(prior,owner,.0001f,"submission order must not select the material");
                prior=owner;
            }
            glReadBuffer(GL_COLOR_ATTACHMENT0);
            assertEquals(GL_NO_ERROR,glGetError());
            overflowOrder(raster,resolve,heads,pool,atlas,buffer,solid,depth);
        }finally{GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);}
    }
    private static int texture(String name,int side,float... rgba){
        return plane(name,side,side,rgba);
    }

    private static int plane(String name,int width,int height,float... rgba){
        int id=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(id,1,GL_RGBA32F,width,height);
        glTextureParameteri(id,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(id,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glClearTexImage(id,0,GL_RGBA,GL_FLOAT,rgba);
        if(name!=null)glBindTextureUnit(DisplayShaderLayout.samplerSlot(name),id);
        return id;
    }

    private static float payload(int field){
        return Float.float16ToFloat((short)(((field&0x4000)<<1)+(field&0x3fff)+0x400));
    }

    private static float probe(int packet,int low,int high,int codes){
        glClearTexImage(packet,0,GL_RGBA,GL_FLOAT,new float[]{-Float.float16ToFloat((short)(0x6800+(codes&4095))),
                payload(codes>>>12),payload(low*1057),payload(high*1057)});
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] result=new float[4];glReadPixels(4,4,1,1,GL_RGBA,GL_FLOAT,result);
        assertEquals(GL_NO_ERROR,glGetError());
        assertEquals(((codes>>>12)&7)==0?0f:13f,result[3]);return result[0];
    }

    private static void withReceiver(boolean reconstruction,int side,Runnable test){
        withReceiver(reconstruction,side,Set.of(),test);
    }

    private static void withReceiver(boolean reconstruction,int side,Set<String> flags,Runnable test){
        withReceiver(reconstruction,side,flags,true,true,test);
    }

    private static void withReceiver(boolean reconstruction,int side,Set<String> flags,boolean optical,boolean trace,Runnable test){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(9,9,"Cutout footprint",0,0);assertNotEquals(0,window);
        try {
            GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
            if(!RenderSystem.isOnRenderThread())RenderSystem.initRenderThread();
            int program=glCreateProgram();
            var values=new java.util.HashMap<>(Map.of("FLOAT_GAIN","1","DEBUG_SPECULAR","0","DIRECTIONAL_SPECULAR","0",
                     "OPTICAL_DIFFUSE",optical?"1":"0","SUN_PENUMBRA","1"));
            if(trace)values.put("RECEIVER_TRACE","2");
            var defines=new ShaderDefines(values,flags);
            for(var stage:ShaderType.values()){
                String vertex=flags.contains("CUTOUT_LAYERS")?"core/cutout_tiles":"core/screenquad";
                var id=Identifier.fromNamespaceAndPath("mcvulkanrt",stage==ShaderType.VERTEX?vertex:"core/terrain_shadow");
                try(var shader=PrecompiledDisplayShaders.loadOpenGl(id,stage,defines)){glAttachShader(program,shader.getShaderId());}
            }
            glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
            glUseProgram(program);glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture(null,side,0,0,0,0),0);glViewport(0,0,side,side);
            float[] frame=new float[60+256];for(int i=0;i<3;i++)for(int j=0;j<4;j++)frame[16*i+5*j]=1;
            frame[48]=.60f;
            frame[53]=Float.intBitsToFloat(reconstruction?1:0); // EvidenceFlags.y
            int buffer=glCreateBuffers();glNamedBufferData(buffer,frame,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"),buffer);
            texture("DepthSampler",side,.02f,0,0,0);
            texture("DirectRefinementSampler",side,0,0,0,0);
            if(trace){
                int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
                glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
                texture("NativeSampler",side,1,1,1,1);
                texture("ReceiverMaterialSampler",side,0,0,0,0);
            }
            if(flags.contains("CUTOUT_LAYERS"))layerBuffer(7,new int[side*side*CutoutLayers.SPILL_WORDS]);
            test.run();
        } finally { GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate(); }
    }

    private static float[] directAt(int x,int y){
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] result=new float[4];glReadPixels(x,y,1,1,GL_RGBA,GL_FLOAT,result);
        assertEquals(GL_NO_ERROR,glGetError());return result;
    }

    private static float direct(int y){return directAt(6,y)[0];}

    @Test void nativeGainReachesOpaqueAndFractionalReceiversWithAndWithoutOpticalPlanes(){
        for(boolean geometry:new boolean[]{false,true})for(boolean layers:new boolean[]{false,true})
        withReceiver(false,3,layers?Set.of("CUTOUT_LAYERS"):Set.of(),geometry,false,()->{
            int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
            texture("NativeSampler",3,layers?0:1,0,0,1);
            texture("ReceiverMaterialSampler",3,1,1,1,0);
            texture("ReceiverMotionSampler",3,0,-1023,SHEET_TAG,DARK_UV2);
            texture("ReceiverPlaneSampler",2,0,0,.02f,.02f);
            // A geometry-only lease still needs a bound, but inaccessible, sampler.
            texture("IndirectSampler",2,1,1,1,1);
            texture("PenumbraSampler",2,-1,0,0,0);
            if(layers){
                int solid=texture("DepthSampler",3,.02f,0,0,0);
                put(solid,1,1,.01f,0,0,0);
                layerBuffer(4,3,3,1,0,0,0,0,0,0x1000001,0,0,0,0,1);
                layerBuffer(5,0,Float.floatToIntBits(.02f),0x800000ff,0x00ffffff,SHEET_GEOMETRY,SHEET_LIGHT);
            }
            int gain=texture("InSampler",2,0,0,0,0);
            float[] grid={.1f,.2f,.3f,.6f};
            for(boolean invert:new boolean[]{false,true}){
                for(int i=0;i<4;i++)put(gain,i%2,i/2,invert?1-grid[i]:grid[i],0,0,1);
                glDrawArrays(GL_TRIANGLES,0,layers?6:3);
                if(layers)glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
                float[] pixel=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,pixel);
                // Without geometry no coarse ray can certify either receiver.
                double value=!geometry?1:invert?.7:.3;
                if(layers)value=(value+.055)*Math.pow(128./255.,1./2.4)-.055;
                assertEquals(GL_NO_ERROR,glGetError());
                assertEquals(value,pixel[0],.003,"geometry="+geometry+", layers="+layers+", invert="+invert);
            }
        });
    }

    @Test void alignedHitCanBeEvaluatedWithoutAnIntermediatePlaneForBothDraws(){
        for(boolean layers:new boolean[]{false,true}){
            float[][] reference=new float[3][4];
            for(boolean inline:new boolean[]{false,true}){
                var flags=new java.util.HashSet<String>();
                if(layers)flags.add("CUTOUT_LAYERS");
                if(inline)flags.add("INLINE_RECEIVER_PLANE");
                withReceiver(false,3,flags,true,false,()->{
                    int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
                    glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
                    texture("NativeSampler",3,layers?0:1,0,0,1);
                    texture("ReceiverMaterialSampler",3,1,1,1,0);
                    texture("ReceiverMotionSampler",3,0,-1023,SHEET_TAG,DARK_UV2);
                    texture("IndirectSampler",3,0,0,0,0);
                    texture("PenumbraSampler",3,-1,0,0,0);
                    texture("InSampler",3,.25f,.25f,.25f,1);
                    int heads=0;
                    if(layers){
                        texture("DepthSampler",3,.01f,0,0,0);
                        heads=layerBuffer(4,3,3,1,0,0,0,0,0,0x1000001,0,0,0,0,1);
                        layerBuffer(5,0,Float.floatToIntBits(.02f),0x800000ff,0x00ffffff,SHEET_GEOMETRY,SHEET_LIGHT);
                    }
                    for(int i=0;i<3;i++){
                        float z=i==0?.02f:i==1?.03f:0;
                        if(inline)texture("ReceiverDistanceSampler",3,0,0,1,z);
                        else texture("ReceiverPlaneSampler",3,0,0,z,z);
                        if(layers){glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);glNamedBufferSubData(heads,32,new int[]{0x1000001});}
                        glDrawArrays(GL_TRIANGLES,0,layers?6:3);
                        float[] rgba=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,rgba);
                        if(inline)assertArrayEquals(reference[i],rgba,.001f,"layers="+layers+", hit="+i);
                        else reference[i]=rgba;
                        assertEquals(GL_NO_ERROR,glGetError());
                    }
                });
            }
            assertTrue(reference[0][0]<reference[1][0]-.2f);
            assertArrayEquals(reference[1],reference[2],.001f);
        }
    }

    // Sprite 1 and zero light levels, encoded as finite normal halves as in receiver_geometry.glsl.
    private static final float SHEET_TAG=Float.float16ToFloat((short)0x401);
    private static final float DARK_UV2=Float.float16ToFloat((short)0x400);
    private static final int SHEET_GEOMETRY=Float.floatToFloat16(-1023f)<<16;
    private static final int SHEET_LIGHT=Float.floatToFloat16(SHEET_TAG)|(Float.floatToFloat16(DARK_UV2)<<16);
    @Test void coincidentDepthCannotOverrideTheAuthoredReceiverPlane(){
        withReceiver(true,17,()->{
            int motion=texture("ReceiverMotionSampler",17,0,0,0,0);
            // Identity clip transform: (a, b, -1) is the unoriented plane normal.
            // Encode the static oblique normal (-.6,0,.8) with the producer's
            // hemisphere quantizer. All three faces intersect the centre ray.
            float encoded=Float.float16ToFloat((short)(0x4400+36+128*36));
            for(int side:new int[]{17,9}){
                int mid=side/2;
                int planes=texture("ReceiverPlaneSampler",side,0,0,0,0);
                texture("InSampler",side,.2f,.2f,.2f,1);
                texture("PenumbraSampler",side,-1,0,0,0);
                texture("IndirectSampler",side,0,0,0,0);
                for(float[] test:new float[][]{{0,-1279,-1,1},{encoded,-1791,.75f,0},
                        {encoded,-2047,.75f,0},{0,-1023,0,.75f}}){
                    put(motion,8,8,test[0],test[1],SHEET_TAG,DARK_UV2);
                    put(planes,mid,mid,test[2],0,.02f,.02f);
                    assertEquals(.2f,directAt(8,8)[0],.001f,"same plane, grid="+side+" packet="+test[1]);
                    put(planes,mid,mid,test[3],0,.02f,.02f);
                    assertEquals(1,directAt(8,8)[0],.001f,"foreign plane, grid="+side+" packet="+test[1]);
                    if(side==17){
                        put(motion,8,8,test[0],test[1],-SHEET_TAG,DARK_UV2);
                        assertEquals(.2f,directAt(8,8)[0],.001f,"material micro-normal at a co-sited hit");
                        put(planes,mid,mid,test[3],0,.03f,.03f);
                        assertEquals(1,directAt(8,8)[0],.001f,"normal mapping never overrides a depth mismatch");
                    }
                }
            }
        });
    }

    @Test void identityConsensusRejectsForeignLightWithoutLosingTheSupportedSheet(){
        withReceiver(true,3,Set.of("RECEIVER_IDENTITY"),()->{
            texture("ReceiverPlaneSampler",2,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",3,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",2,0,0,0,0);
            texture("PenumbraSampler",2,0,0,0,0);
            int gain=texture("InSampler",2,.2f,.3f,.4f,1);
            int ids=glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(ids,1,GL_RGBA32UI,2,2);
            glTextureParameteri(ids,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTextureParameteri(ids,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glBindTextureUnit(DisplayShaderLayout.samplerSlot("ReceiverIdentitySampler"),ids);
            for(int slot:new int[]{0,54,1527})for(int foreign=0;foreign<4;foreign++){
                glClearTexImage(gain,0,GL_RGBA,GL_FLOAT,new float[]{.2f,.3f,.4f,1});
                glClearTexImage(ids,0,GL_RGBA_INTEGER,GL_UNSIGNED_INT,new int[]{slot,3,1,1});
                put(gain,foreign%2,foreign/2,2,0,0,1);
                glTextureSubImage2D(ids,0,foreign%2,foreign/2,1,1,GL_RGBA_INTEGER,GL_UNSIGNED_INT,new int[]{slot+1,3,1,1});
                assertArrayEquals(new float[]{.2f,.3f,.4f,0},directAt(1,1),1e-5f,"three certified taps, one foreign");
                int other=3-foreign;
                glTextureSubImage2D(ids,0,other%2,other/2,1,1,GL_RGBA_INTEGER,GL_UNSIGNED_INT,new int[]{slot+1,3,2,1});
                assertEquals(1,directAt(1,1)[0],1e-5f,"no unique owner");
                // Same plane and sprite, 2:2 split across a section. A fully
                // measured shadow is not ambiguous because the mesh was split.
                put(gain,foreign%2,foreign/2,.4f,.5f,.6f,128f/255);
                assertArrayEquals(new float[]{.25f,.35f,.45f,0},directAt(1,1),1e-5f,"continuous shadow across instances");
                put(gain,foreign%2,foreign/2,.4f,.5f,.6f,0);
                assertEquals(1,directAt(1,1)[0],1e-5f,"an unresolved hit cannot certify a handoff");
                glClearTexImage(ids,0,GL_RGBA_INTEGER,GL_UNSIGNED_INT,new int[]{slot,3,1,0});
                assertEquals(1,directAt(1,1)[0],1e-5f,"no valid native identity");
            }
        });
    }

    @Test void marginalPlaneSupportCannotTurnOneTapIntoAFullShadow(){
        withReceiver(true,17,()->{
            int planes=texture("ReceiverPlaneSampler",9,0,0,0,0);
            texture("ReceiverMotionSampler",17,0,-1023,SHEET_TAG,DARK_UV2);
            texture("InSampler",9,.2f,.2f,.2f,1);
            texture("PenumbraSampler",9,-1,0,0,0);
            texture("IndirectSampler",9,0,0,0,0);
            // Reverse depth .02, zero slope: the plane test fades out at 4e-6.
            // Keep the sample position fixed and vary only its residual.
            float last=1;
            for(int step=0;step<=40;step++){
                float z=.02f+(40-step)*1e-7f;
                put(planes,4,4,0,0,z,z);
                float gain=directAt(8,8)[0];
                assertTrue(gain<=last+.001f && last-gain<.18f,"support discontinuity, step="+step+" "+last+" -> "+gain);
                last=gain;
            }
            assertEquals(.2f,last,.001f,"the fully supported ray still owns its shadow");
        });
    }

    @Test void aNinthWitnessIsUsableOnlyIfItWinsItsCoplanarTie(){
        withReceiver(true,3,Set.of("CUTOUT_LAYERS"),true,false,()->{
            int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
            texture("DepthSampler",3,.01f,0,0,0);texture("NativeSampler",3,0,0,0,1);
            texture("ReceiverMotionSampler",3,0,0,0,0);texture("ReceiverMaterialSampler",3,0,0,0,0);
            texture("ReceiverPlaneSampler",2,0,0,.02f,.02f);texture("InSampler",2,.2f,.2f,.2f,1);
            texture("IndirectSampler",2,0,0,0,0);texture("PenumbraSampler",2,0,0,0,0);
            int[] heads=new int[4+9+1],nodes=new int[6*(1+8*10)];
            heads[0]=heads[1]=3;heads[heads.length-1]=1;
            int foreign=(SHEET_LIGHT&0xffff0000)|0x402;
            for(boolean same:new boolean[]{true,false,true}){
                int n=0;
                for(int p=0;p<9;p++){
                    int count=p==4?1:10;
                    heads[4+p]=(count<<24)|(n+1);
                    for(int i=0;i<count;i++,n++){
                        int offset=6*n;
                        nodes[offset]=i+1<count?n+2:0;
                        nodes[offset+1]=Float.floatToIntBits(p==4||i>=8?.02f:.03f+(8-i)*.001f);
                        nodes[offset+2]=p==4||i==8?0x800000ff:0x01000000;
                        nodes[offset+4]=SHEET_GEOMETRY;
                        // The lower-alpha coplanar loser must not supply a witness.
                        nodes[offset+5]=p!=4&&i==8&&!same?foreign:SHEET_LIGHT;
                    }
                }
                heads[2]=n;layerBuffer(4,heads);layerBuffer(5,nodes);
                glDrawArrays(GL_TRIANGLES,0,6);glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
                float[] result=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,result);
                double expected=((same?.2:1)+.055)*Math.pow(128./255.,1./2.4)-.055;
                assertEquals(expected,result[0],.003,"ninth layer, same winner="+same);
                assertEquals(GL_NO_ERROR,glGetError());
            }
        });
    }

    @Test void reconstructedLayersOnlyApplyIrradianceToTheCertifiedReceiver(){
        withReceiver(true,3,Set.of("CUTOUT_LAYERS"),true,false,()->{
            int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            texture("NativeSampler",3,0,0,0,1);
            // The four coarse rays land on fully covered texels of the back sheet.
            // Only the centre contains the two partially covered crossings.
            int depth=texture("DepthSampler",3,.02f,0,0,0);
            put(depth,1,1,.01f,0,0,0);
            texture("ReceiverMaterialSampler",3,0,0,0,0);
            texture("ReceiverMotionSampler",3,0,-1023,SHEET_TAG,DARK_UV2);
            texture("ReceiverPlaneSampler",2,0,0,.02f,.02f);
            texture("IndirectSampler",2,.2f,.2f,0,1);
            texture("PenumbraSampler",2,-1,0,0,0);texture("InSampler",2,.4f,.4f,.4f,1);
            int heads=layerBuffer(4,3,3,2,0,0,0,0,0,0x2000001,0,0,0,0,1);
            int pool=layerBuffer(5,new int[12]);
            for(boolean reverse:new boolean[]{false,true}){
                int front=0x800000ff,back=0x8000ff00;
                // Reverse allocation order, not the sorted links published by the producer.
                glNamedBufferSubData(pool,0,new int[]{reverse?0:2,Float.floatToIntBits(reverse?.02f:.03f),reverse?back:front,reverse?0xff00:0xff,SHEET_GEOMETRY,SHEET_LIGHT,
                        reverse?1:0,Float.floatToIntBits(reverse?.03f:.02f),reverse?front:back,reverse?0xff:0xff00,SHEET_GEOMETRY,SHEET_LIGHT});
                for(int gi:new int[]{0,1,0}){
                    glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
                    glNamedBufferSubData(heads,32,new int[]{reverse?0x2000002:0x2000001});
                    glNamedBufferSubData(frame,208,new int[]{gi});glDrawArrays(GL_TRIANGLES,0,6);
                    float[] pixel=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,pixel);
                    double a=128./255.,green=(1-a)*a*(Math.pow((.4+.055)/1.055,2.4)+gi*.2);
                    assertEquals(1.055*Math.pow(a,1./2.4)-.055,pixel[0],.003,"foreign foreground cannot borrow the back hit");
                    assertEquals(1.055*Math.pow(green,1./2.4)-.055,pixel[1],.003,"back layer owns gain and irradiance");
                    assertEquals(GL_NO_ERROR,glGetError());
                }
            }
            // Lighting selected node 2 in the reversed list. Publish it only
            // now, with the former raster inputs detached from the lighting pass.
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glUseProgram(coverageProgram("cutout_tiles","cutout_owner",Map.of()));
            glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            for(int i=0;i<2;i++)glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0+i,GL_TEXTURE_2D,texture(null,3,.5f,.5f,.5f,.5f),0);
            glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1});
            int z=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(z,1,GL_DEPTH_COMPONENT32F,3,3);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,z,0);
            glEnable(GL_DEPTH_TEST);glDepthFunc(GL_ALWAYS);glClearDepth(.01);glClear(GL_DEPTH_BUFFER_BIT);
            glDrawArrays(GL_TRIANGLES,0,6);
            float[] result=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,result);
            assertArrayEquals(new float[]{1,0,0,0},result,.001f);
            glReadPixels(1,1,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,result);assertEquals(.03f,result[0],1.e-6);
            glReadPixels(0,0,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,result);assertEquals(.01f,result[0],1.e-6);
            assertEquals(GL_NO_ERROR,glGetError());
        });
    }

    @Test void fallbackAtEqualDepthRespectsOpaqueOwnerAndPublishesTheWinningSheet(){
        withReceiver(false,3,Set.of("CUTOUT_LAYERS"),false,false,()->{
            int fog=glCreateBuffers();glNamedBufferData(fog,new float[64],GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("Fog"),fog);
            texture("NativeSampler",3,1,0,0,1);texture("DepthSampler",3,.02f,0,0,0);
            texture("ReceiverMaterialSampler",3,1,0,0,0);
            texture("ReceiverMotionSampler",3,0,0,0,0);
            texture("InSampler",2,1,1,1,1);
            int heads=layerBuffer(4,3,3,2,1,0,0,0,0,0x1000001,0,0,0,0,3);
            layerBuffer(5,0x80000000,Float.floatToIntBits(.02f),0x8000ff00,0xff00,0,0);
            int[] records=new int[9*CutoutLayers.SPILL_WORDS];
            int[] packet={Float.floatToIntBits(.02f),0x8000ff00,0xff00,0,0};
            int start=4*CutoutLayers.SPILL_WORDS;
            System.arraycopy(packet,0,records,start,packet.length);
            int spillBuffer=layerBuffer(7,records);
            for(boolean spill:new boolean[]{false,true}){
                if(spill){
                    texture("DepthSampler",3,.01f,0,0,0);
                    glNamedBufferSubData(heads,32,new int[]{97<<24});
                }
                glClearBufferfv(GL_COLOR,0,new float[]{1,0,0,1});glDrawArrays(GL_TRIANGLES,0,6);
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
                int[] key=new int[1];glGetNamedBufferSubData(spillBuffer,4L*(start+5),key);
                assertEquals(spill?0xc0ffffff:0,key[0]);
                glGetNamedBufferSubData(heads,32,key);
                assertEquals(spill?97<<24:0x1000001,key[0]);
                float[] colour=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,colour);
                assertEquals(1,colour[spill?1:0],.001);
            }
            glUseProgram(coverageProgram("cutout_tiles","cutout_owner",Map.of()));
            glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            for(int i=0;i<2;i++)glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0+i,GL_TEXTURE_2D,texture(null,3,0,0,0,0),0);
            glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1});
            glDrawArrays(GL_TRIANGLES,0,6);glReadBuffer(GL_COLOR_ATTACHMENT1);
            float[] published=new float[4];glReadPixels(1,1,1,1,GL_RGBA,GL_FLOAT,published);
            assertEquals(0x80000000,Float.floatToRawIntBits(published[3]));
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);glGetNamedBufferSubData(spillBuffer,0,records);
            assertArrayEquals(new int[records.length],records);
            assertEquals(GL_NO_ERROR,glGetError());
        });
    }

    @Test void quarterGridKeepsTheShadowOnTheSameBladeAcrossWindPhases(){
        withReceiver(true,9,()->{
            // Recorded reverse projection, view rotation and vector projection. Only the
            // raster depth and wind phase change; all RT samples stay fixed at frame 15.
            float[] frame={
                1.3629959f,0,0,0,0,.795435811f,0,0,0,0,0,19.999511f,0,0,-1,.00048828125f,
                .510542989f,.152266681f,-.846262753f,0,-7.4505806e-9f,.98419559f,.177084714f,0,
                .859852135f,-.0904093683f,.502474189f,0,0,0,0,1,
                .37457412f,.191425479f,-2.0661217e-5f,.846262753f,-5.4663265e-9f,1.2373036f,4.323463e-6f,-.177084714f,
                .630854529f,-.113660168f,1.22677362e-5f,-.502474189f,0,0,.0500012226f,0,.60f,0,0,0};
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),0,frame);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","DirectRefinementSampler"})
                plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1299,695,1,1);
            // The perpendicular sheet passes through the receiver only at one phase.
            put(planes,323,197,-.00216247048f,.00087675406f,.00610152865f,.00602864707f);
            put(gain,323,197,.205078125f,.23291015625f,.32421875f,0);
            put(planes,328,203,.03065457754f,.00080751616f,.00561775966f,.00636077253f);
            put(planes,328,204,.03065457381f,.00080751599f,.00561775872f,.00635645352f);
            float[] shadow={.1790771484375f,.205078125f,.29248046875f,.2509765625f};
            for(int y=203;y<=204;y++)put(gain,328,y,shadow);
            float[] z={.00601015147f,.00600751443f,.00600588880f,.00600373605f};
            float[] wind={.273681641f,.311279297f,.335205078f,.366210938f};
            put(depth,1299,695,z[0],0,0,0);
            put(motion,1299,695,wind[0],-1243,SHEET_TAG,DARK_UV2);
            assertEquals(1f,directAt(1299,695)[0],.0001f,"distant pair alone cannot fill a local hole");
            // Complete the local quarter grid from the recorded shadow plane.
            // No change to the rest-space samples between wind phases.
            float[] blade={.03065457754f,.00080751616f,.00561775966f};
            for(int row=196;row<=201;row++)for(int col=324;col<=331;col++){
                float hit=blade[0]*((col+.5f)/320-1)+blade[1]*(1-(row+.5f)/187)+blade[2];
                put(planes,col,row,blade[0],blade[1],blade[2],hit);
                put(gain,col,row,shadow);
            }
            float[] observed=bladePhases(depth,motion,frame,blade,1299,798,-1243,z,wind);
            System.out.println("QUARTER_BLADE_GAIN "+java.util.Arrays.toString(observed));
            for(float value:observed)assertEquals(shadow[0],value,1e-4f,"same-plane shadow, not neutral or the crossing sheet");
            // Same blade, adjacent pixel: nearest shadow sample at 0.5012 and 0.4978 blocks.
            float[] boundary=bladePhases(depth,motion,frame,blade,1298,796,-1243,
                    new float[]{.00599537231f,.00599835720f},new float[]{.172241211f,.129394531f});
            // The projected vertical straddles a half-texel, but the same pair is present.
            float[] slit=bladePhases(depth,motion,frame,blade,1319,792,-1243,
                    new float[]{.00653124275f,.00653546350f},new float[]{-.221435547f,-.27734375f});
            System.out.println("QUARTER_BLADE_SLIT "+java.util.Arrays.toString(slit));
            // A grazing view separates the nearest same-plane texel from the
            // projected vertical by more than the width of the search strip.
            float[] diagonal=bladePhases(depth,motion,frame,blade,1300,787,-1243,
                    new float[]{.00605031522f,.00604749098f},new float[]{.209472656f,.25f});
            System.out.println("QUARTER_BLADE_DIAGONAL "+java.util.Arrays.toString(diagonal));
            // A bright blade at a grid transition. The nearby pair stays lit while the
            // primary weight drops below .01; a darker, more distant pair is also visible.
            glClearTexImage(planes,0,GL_RGBA,GL_FLOAT,new float[4]);
            put(planes,319,195,-.00228712428f,.00092729379f,.00645465404f,.00641607773f);
            put(planes,319,196,-.00228712428f,.00092729379f,.00645465404f,.00641111936f);
            put(planes,318,199,-.00228712428f,.00092729379f,.00645465404f,.00640338985f);
            put(planes,318,200,-.00228712428f,.00092729379f,.00645465404f,.00639843103f);
            put(gain,319,195,1.099609375f,.951171875f,.667480469f,.2509765625f);
            put(gain,319,196,.9990234375f,.870117188f,.637695313f,0);
            for(int y=199;y<=200;y++)put(gain,318,y,.184570313f,.212280273f,.303710938f,0);
            float[] litBlade={-.00228712428f,.00092729379f,.00645465404f};
            for(int row=195;row<=196;row++){
                float hit=litBlade[0]*(320.5f/320-1)+litBlade[1]*(1-(row+.5f)/187)+litBlade[2];
                put(planes,320,row,litBlade[0],litBlade[1],litBlade[2],hit);
                put(gain,320,row,1.099609375f,.951171875f,.667480469f,.2509765625f);
            }
            float[] bright=bladePhases(depth,motion,frame,litBlade,1279,781,-1499,
                    new float[]{.00642005214f,.00642033899f,.00642055459f},new float[]{-.91015625f,-.945800781f,-.972167969f});
            System.out.println("QUARTER_BLADE_BOUNDARY "+java.util.Arrays.toString(boundary)+" nearLit="+java.util.Arrays.toString(bright));
            assertAll(()->{for(float v:boundary)assertEquals(shadow[0],v,.001f,"continuous same-sheet shadow");},
                    ()->{for(float v:slit)assertEquals(shadow[0],v,.001f,"subpixel vertical motion must retain the shadow");},
                    ()->{for(float v:diagonal)assertEquals(shadow[0],v,.001f,"diagonal same-sheet shadow");},
                    ()->{for(float v:bright)assertEquals(1.099609375f,v,.001f,"nearest lit pair must remain lit");});
        });
    }

    private static float[] bladePhases(int depth,int motion,float[] frame,float[] blade,int x,int top,int code,float[] z,float[] wind){
        int y=1493-top;
        glScissor(x,y,1,1);
        float[] values=new float[z.length];
        // Translate the homogeneous rest plane, not just the recorded centre.
        // Its visible depth satisfies a*x+b*y+c-z = dot(plane, windClip) * viewW.
        float[] displacement=new float[4];
        for(int j=0;j<4;j++)displacement[j]=frame[32+j]*.024f+frame[40+j]*.011f;
        float shift=blade[0]*displacement[0]+blade[1]*displacement[1]-displacement[2]+blade[2]*displacement[3];
        for(int i=0;i<z.length;i++){
            float k=wind[i]*shift;
            for(int py=y-5;py<=y+5;py++)for(int px=x-5;px<=x+5;px++){
                float rest=blade[0]*((px+.5f)/1280-1)+blade[1]*((py+.5f)/747-1)+blade[2];
                put(depth,px,py,(rest-k*frame[15])/(1+k*frame[11]),0,0,0);
                put(motion,px,py,wind[i],code,SHEET_TAG,DARK_UV2);
            }
            put(depth,x,y,z[i],0,0,0);
            values[i]=directAt(x,y)[0];
            put(motion,x,y,0,code,SHEET_TAG,DARK_UV2);
            assertEquals(1f,directAt(x,y)[0],.0001f,"the displaced sheet cannot match at rest");
        }
        return values;
    }

    private static void put(int texture,int x,int y,float... rgba){
        glTextureSubImage2D(texture,0,x,y,1,1,GL_RGBA,GL_FLOAT,rgba);
    }

    @Test void horizontalAndVerticalThinShadowUseCertifiedEndpoints(){
        withReceiver(false,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,1,1,1,1);
            int packets=texture("PenumbraSampler",4,1,0,0,0);
            // Both axes project to 1.625. The pixel covers sites 4,5,6 with
            // weights 1/4,1/2,1/4. The peer at site 8 is the dark endpoint.
            for(boolean vertical:new boolean[]{false,true}){
                glClearTexImage(gain,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
                for(int lane=1;lane<=2;lane++){
                    put(gain,vertical?2:lane,vertical?lane:2,.4f,.5f,.6f,1);
                    put(packets,vertical?2:lane,vertical?lane:2,-1.5f,0,0,0);
                }
                for(int pattern:new int[]{31,15,0,-42624,-65504,511}){
                    for(int lane=1;lane<=2;lane++)put(packets,vertical?1:lane,vertical?lane:1,1.5f,0,
                            vertical?pattern:0,vertical?0:pattern);
                    boolean valid=pattern==31||pattern==15;
                    float dark=valid?(pattern==31?.75f:1):.625f;
                    assertArrayEquals(new float[]{1-.6f*dark,1-.5f*dark,1-.4f*dark,valid?26:0},directAt(8,7),1e-5f,
                            "vertical="+vertical+", pattern="+pattern);
                }
            }
        });
    }

    @Test void segmentVisibilityUsesOnlyTheCurrentOpaqueReceiversResponse(){
        withReceiver(true,16,()->{
            int buffer=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(buffer,224,new float[]{.6f,.4f,.2f,0});
            int[] table=new int[256];
            for(int i=0;i<256;i++)table[i]=(i/16)*0x111111;
            glNamedBufferSubData(buffer,240,table);
            int plane=texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            int motion=texture("ReceiverMotionSampler",16,0,1023,SHEET_TAG,2);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,1,1,1,1);
            int packets=texture("PenumbraSampler",4,1,0,0,0);
            // Pixel (8,7) lies at .625 inside both parallel links. Both
            // endpoints are lit but samples 2..7 are all occluded.
            for(int lane=1;lane<=2;lane++)put(packets,lane,1,1.5f,0,0,259);
            float[] expected={.4f,.6f,.8f,28};
            assertArrayEquals(expected,directAt(8,7),.0001f);
            put(packets,2,1,1.5f,0,0,0);
            assertEquals(1,directAt(8,7)[0],.0001f,"broken link");
            // The receiving sprite is thinner than the grid. The other
            // sprite's RGB is intentionally wrong for this receiver.
            put(motion,8,7,0,1023,Float.float16ToFloat((short)0x402),2);
            for(int lane=1;lane<=2;lane++){
                put(gain,lane,2,.1f,.9f,.2f,1);
                put(packets,lane,2,-1,0,0,0);
            }
            for(int code:new int[]{7,-2}){
                for(int lane=1;lane<=2;lane++)put(packets,lane,1,1.5f,0,0,code);
                assertArrayEquals(expected,directAt(8,7),.0001f,"visibility, not borrowed material RGB");
            }
            put(plane,1,1,0,0,.04f,.04f);
            assertEquals(1,directAt(8,7)[0],.0001f,"different depth");
            put(plane,1,1,0,0,.02f,.02f);
            put(motion,8,7,0,-1023,SHEET_TAG,2);
            assertEquals(1,directAt(8,7)[0],.0001f,"cutout cannot borrow opaque support");
        });
    }

    @Test void shortLinksNeedTwoMeasuredCrossingsAndAnUnbrokenFootprint(){
        withReceiver(true,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,1,1,1,1);
            int links=texture("PenumbraSampler",4,0,0,0,0);
            // Display (8,7) -> top-down (1.625,1.625). A crossing at
            // 79.5/128 is half a bracket to the lit side of the pixel centre.
            for(boolean alongX:new boolean[]{false,true})for(int sign:new int[]{1,-1}){
                for(int lane=1;lane<=2;lane++)for(int x=1;x<=2;x++){
                    int u=alongX?x:lane,v=alongX?lane:x;
                    float side=(x==1?-1:1)*sign,g=side<0?.4f:1f;
                    put(gain,u,v,g,g,g,1);
                    put(links,u,v,side*(x==1?1.5f:1f),0,alongX&&x==1?-80:0,!alongX&&x==1?-80:0);
                }
                float[] sample=directAt(8,7);
                assertEquals(27,sample[3]);assertEquals(.7f+sign*.6f/64,sample[0],1.e-5f);
                put(links,alongX?1:2,alongX?2:1,-sign,0,0,0);
                assertEquals(.7f+sign*.075f,directAt(8,7)[0],1.e-5f,"missing crossing");
                // A saddle can have two partial links with no unique line.
                put(links,2,2,-sign,0,0,0);
                put(links,1,1,-sign*1.5f,0,-80,-80);
                put(links,alongX?1:2,alongX?2:1,sign,0,0,0);
                assertEquals(.7f+sign*.075f,directAt(8,7)[0],1.e-5f,"broken saddle");
            }
        });
    }

    @Test void adjacentCrossingsKeepTheInteriorOfAProjectedBlockCorner(){
        withReceiver(true,9,()->{
            // Recorded on a horizontal sandstone receiver. One crossing is on
            // the Z wall, the other on the projected X wall, not one diagonal.
            float[] frame=new float[52];
            float[] view={1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                    -.024432063f,.35010284f,-.93639255f,205,0,.93667215f,.35020739f,128,
                    .9997015f,.0085562915f,-.022884846f,329,.9817313f,.23246989f,.72907573f,.00465f};
            System.arraycopy(view,0,frame,0,view.length);
            // Same orientation as reviewCamera; retain this capture's world origin.
            float[] vectors={-.0179252653f,.440139653f,-2.28617052e-5f,.936392546f,0,1.17755844f,8.55019414e-6f,-.350207388f,
                    .733458921f,.010756734f,-5.58725716e-7f,.0228848457f,0,0,.0500012226f,0};
            System.arraycopy(vectors,0,frame,32,vectors.length);
            frame[48]=.3849694f;frame[50]=-.184574f;
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame")),0,frame);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            for(int y=647;y<=655;y++)for(int x=288;x<=296;x++)
                put(depth,x,y,.00120593f-.00261754f*(y+.5f-747)/747,0,0,0);
            put(depth,292,650,.00154406775f,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,1,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            for(int x=72;x<=73;x++){
                put(planes,x,210,0,-.00261754f,.00120593f,.00153487f);
                put(planes,x,211,0,-.00261754f,.00120593f,.00154887f);
            }
            put(gain,72,211,.41723633f,.41723633f,.41723633f,1);
            put(packets,72,210,1.5f,.16f,0,1);
            put(packets,72,211,-1.5f,.47f,496,508);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(290,650,3,1);
            float[] color=directAt(292,650);
            // The right column owns no crossing. Its only dark contributor is bottom-left.
            float lower=843.5f*374/1494-210.5f;
            assertEquals(0,color[3]);
            assertEquals(1-(1-.41723633f)*.375f*lower,color[0],.0001f);
            float[] interior=directAt(290,650);
            assertEquals(26,interior[3]);
            assertEquals(.41723633f,interior[0],.025f,"both measured axes put this pixel inside the shadow");
        });
    }

    @Test void partialCellUsesItsOnlyCertifiedReceiverBoundary(){
        withReceiver(false,32,()->{
            int planes=texture("ReceiverPlaneSampler",8,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",32,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",8,0,0,0,0);
            int gain=texture("InSampler",8,1,1,1,1);
            int packets=texture("PenumbraSampler",8,0,0,0,0);
            // Only q->s has a measured crossing. Both endpoints are on the
            // target receiver; p/r have no contour information.
            put(packets,4,3,1.5f,.03f,0,3);
            put(packets,4,4,-1.5f,.03f,0,0);
            put(gain,4,4,.47f,.47f,.47f,1);
            assertEquals(26,directAt(17,14)[3]);
            assertEquals(.47f,directAt(17,14)[0],1e-3f,"measured boundary resolves the dark side in its own column");
            put(planes,4,4,0,0,0,0);
            assertEquals(1f,directAt(17,14)[0],1e-4f,"reject a link whose endpoint is not the target receiver");
        });
    }

    private static void reviewCamera(){
            // sheetWeight reconstructs the world normal with the vector projection.
            float[] frame={
                1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                -.024432063f,.35010284f,-.93639255f,193,0,.93667215f,.35020739f,128,
                .9997015f,.0085562915f,-.022884846f,329,.81869649f,.23246989f,.43181757f,.00465f,
                -.0179252653f,.440139653f,-2.28617052e-5f,.936392546f,0,1.17755844f,8.55019414e-6f,-.350207388f,
                .733458921f,.010756734f,-5.58725716e-7f,.0228848457f,0,0,.0500012226f,0,.3849694f,0,0,0};
            int buffer=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(buffer,0,frame);
    }

    @Test void measuredGroundFootprintDoesNotPumpAgainstAnOccludingWall(){
        withReceiver(true,9,()->{
            reviewCamera();
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            for(int y=691;y<=698;y++)for(int x=1072;x<=1082;x++)
                put(depth,x,y,.00099173666f-.0021618512f*(y+.5f-747)/747,0,0,0);
            put(depth,1075,695,.0011407788f,0,0,0);
            put(depth,1078,695,.0011407788f,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            put(planes,268,199,-.008080233f,-.000040359864f,-.00016012315f,.0011429871f);
            put(planes,269,199,0,-.0021618512f,.00099173666f,.0011362454f);
            put(planes,268,200,0,-.0021618516f,.00099173677f,.0011478064f);
            put(planes,269,200,0,-.0021618512f,.00099173666f,.0011478062f);
            put(packets,269,199,1,0,0,0);
            put(packets,268,200,-1.5f,.030792236f,384,0);
            put(packets,269,200,1,0,0,0);
            float dark=.47045898f;
            put(gain,268,200,dark,dark,dark,.5019531f);
            // Freeze the entire frame-53 footprint, including the measured crossing.
            // Move only the query on Y=111; the second phase uses frame 54's raster depth.
            put(depth,1074,693,.0011465701f,0,0,0);
            glScissor(1074,693,5,3);
            float[] wallAnchor=directAt(1075,695);
            float a=directAt(1075,694)[0],b=directAt(1074,693)[0],lit=directAt(1078,695)[0];
            put(planes,268,200,0,0,0,0);
            float rejected=directAt(1075,695)[0];
            // Top left is the wall, so normalize only over the three ground rays.
            float lower=798.5f*374/1494-199.5f;
            float darkShare=.625f*lower/(lower+.375f*(1-lower));
            assertAll(()->assertEquals(0,wallAnchor[3]),
                    ()->assertEquals(1-(1-dark)*darkShare,wallAnchor[0],.0001f,"no extrapolation from a wall anchor"),
                    ()->assertEquals(a,b,.0001f,"same shadow, different phase"),
                    ()->assertEquals(dark,a,.0001f,"no gray band on the dark side"),
                    ()->assertEquals(1f,lit,.0001f,"retain daylight"),
                    ()->assertEquals(1f,rejected,.0001f,"no borrowing from a foreign plane"));
        });
    }

    @Test void grazingGroundCrossingStaysOnTheProjectedBlockFace(){
        withReceiver(true,9,()->{
            reviewCamera();
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(frame,19*4,new float[]{194});
            glNamedBufferSubData(frame,50*4,new float[]{-.18457307f});
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            for(int y=838;y<=847;y++)for(int x=1444;x<=1452;x++)
                put(depth,x,y,.00099173677f-.0021618516f*(y+.5f-747)/747,0,0,0);
            put(depth,1446,843,.0007124613f,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            // 57/58: both crossing brackets include Z=343. The screen-space
            // ordinate of the same ground point moves by a display pixel.
            put(planes,361,162,0,-.0021618516f,.00099173677f,.0007085f);
            put(planes,362,162,0,-.0021618516f,.00099173677f,.0007085f);
            put(planes,361,163,0,-.0021618516f,.00099173677f,.00072006f);
            put(planes,362,163,0,-.00229503f,.00105434f,.00076592f);
            put(packets,361,162,-1.5f,.012550354f,0,480);
            put(packets,362,162,-1,0,0,0);
            put(packets,361,163,1,0,0,0);
            put(packets,362,163,-1,0,0,0);
            put(gain,361,162,.4411621f,.4416504f,.4416504f,1);
            put(gain,362,162,.4387207f,.43896484f,.439209f,1);
            put(gain,361,163,.9990234f,.9995117f,.9995117f,1);
            put(gain,362,163,.4526367f,.4526367f,.4526367f,.25097656f);
            put(depth,1446,842,.0007153552f,0,0,0);
            glScissor(1446,842,1,2);
            glNamedBufferSubData(frame,28*4,new float[]{.48516415f,.23246989f,.44810569f});
            float[] a=directAt(1446,843);
            glNamedBufferSubData(frame,28*4,new float[]{.65178107f,.23246989f,.45217772f});
            float[] b=directAt(1446,842);
            assertEquals(26,a[3]);
            assertEquals(.4411621f,a[0],.001f);
            // The second pixel belongs to the lit row, with no outgoing link.
            // The raised bottom-right face is not part of its ground footprint.
            float lower=651.5f*374/1494-162.5f;
            float upperGain=.875f*.4411621f+.125f*.4387207f;
            assertEquals(0,b[3]);
            assertEquals(((1-lower)*upperGain+lower*.875f*.9990234f)/(1-.125f*lower),b[0],.001f);
            put(gain,362,163,3,3,3,1);
            assertEquals(b[0],directAt(1446,842)[0],.0001f,"raised face cannot light the ground");
        });
    }

    @Test void recordedPartialCellsRespectTheOwnerColumnAndShadowPolarity(){
        withReceiver(true,9,()->{
            reviewCamera();
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            for(int y=690;y<=698;y++)for(int x=1072;x<=1080;x++)
                put(depth,x,y,.00099173666f-.0021618512f*(y+.5f-747)/747,0,0,0);
            put(depth,1075,695,.0011407788f,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            // Dolly 53: left column, top tap on the wall. Only the right column has a link.
            put(planes,268,199,-.008080233f,-.000040359864f,-.00016012315f,.0011429871f);
            put(planes,269,199,0,-.0021618512f,.00099173666f,.0011362454f);
            put(planes,268,200,0,-.0021618516f,.00099173677f,.0011478064f);
            put(planes,269,200,0,-.0021618512f,.00099173666f,.0011478062f);
            put(packets,269,199,1.5f,.01499176f,0,127);
            put(packets,268,200,-1,0,0,0);
            put(packets,269,200,-1.5f,0,510,510);
            put(gain,268,200,.47045898f,.47045898f,.47045898f,.5019531f);
            put(gain,269,200,.47705078f,.47705078f,.47705078f,.5019531f);
            glScissor(1075,695,1,1);float[] left=directAt(1075,695);
            // Dolly 88: the first seven bits are dark. Zero lit coverage must select q, not s.
            int buffer=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(buffer,19*4,new float[]{199});
            glNamedBufferSubData(buffer,28*4,new float[]{.65028852f,.23246989f,.57433861f});
            for(int y=834;y<=843;y++)for(int x=1400;x<=1408;x++)
                put(depth,x,y,.00099173666f-.0021618512f*(y+.5f-747)/747,0,0,0);
            put(depth,1404,840,.00072114187f,0,0,0);
            for(int x=350;x<=351;x++)for(int y=163;y<=164;y++)
                put(planes,x,y,0,-.0021618512f,.00099173666f,y==163?.00072006f:.00073162f);
            put(gain,350,163,.60498047f,.60498047f,.60498047f,0);
            put(gain,351,163,.50878906f,.50878906f,.50878906f,1);
            put(packets,351,163,-1.5f,.23327637f,0,384);
            put(packets,350,164,1,0,0,0);
            put(packets,351,164,1.5f,.78710938f,3,0);
            glScissor(1404,840,1,1);float[] right=directAt(1404,840);
            assertAll(()->assertEquals(0,left[3]),()->assertEquals(26,right[3]),
                      ()->assertEquals(.66661375f,left[0],.0002f,"keep the same-plane fallback outside the measured column"),
                      ()->assertEquals(.50878906f,right[0],.0002f,"dark owner supplies the dark endpoint"));
        });
    }

    @Test void diskRequiresLocalEndpointsAndCannotBorrowADistantRadius(){
        withReceiver(false,32,()->{
            int planes=texture("ReceiverPlaneSampler",8,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",32,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",8,0,0,0,0);
            int gain=texture("InSampler",8,.4f,.4f,.4f,1);
            int packets=texture("PenumbraSampler",8,-1,0,0,0);
            for(int x=0;x<=5;x++){
                put(gain,x,4,1,1,1,1);
                put(packets,x,4,1,0,0,0);
                put(packets,x,3,-1.5f,x==0?.74f:0,0,x==0?508:510);
            }
            // Grid y=3.375, local boundary y=3.5625. Only the packet at
            // the anchor can establish a disk; the distant x=0 radius cannot.
            put(packets,4,3,-1,0,0,0);
            assertEquals(.4f+.6f*.375f,directAt(19,16)[0],1e-5f);
            put(packets,4,3,-1,-1.5f,0,-4.5625f);
            float[] lit=directAt(19,16);
            assertEquals(11,lit[3]);
            float t=-.1875f/.5f;
            assertEquals(.4f+.6f*(.5f+t*(.63661977f-.13661977f*t*t)),lit[0],1e-4f);
            put(packets,2,3,-1,0,0,0);
            assertArrayEquals(lit,directAt(19,16),1e-5f,"a disconnected blocker cannot supply a radius");
            for(int x=4;x<=5;x++)put(planes,x,4,0,0,.04f,.04f);
            assertEquals(.4f,directAt(19,16)[0],1e-5f,"a foreign surface cannot be the lit endpoint");
        });
    }

    private static void dollyCamera(double x,double y,double z){
            float[] frame={
                1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                .94380087f,-.123277895f,.30666342f,180,0,.92783624f,.37298775f,114,
                -.33051458f,-.35202616f,.87569267f,184,.217f,.76461989f,.532f,1,
                .69244587f,-.15498157f,7.487083e-6f,-.30666342f,0,1.16645014f,9.106368e-6f,-.37298775f,
                -.24249125f,-.4425576f,2.137974e-5f,-.87569267f,0,0,.0500012226f,0,0,0,0,0};
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            frame[19]=(float)Math.floor(x);frame[23]=(float)Math.floor(y);frame[27]=(float)Math.floor(z);
            frame[28]=(float)(x-Math.floor(x));frame[29]=(float)(y-Math.floor(y));frame[30]=(float)(z-Math.floor(z));
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),0,frame);
    }

    // Rasterize only the local patch of the captured face. A coarse ray needs
    // continuous reverse-Z and sprite evidence, not just the depth at the query.
    private static void dollyPatch(int depth,int motion,int x0,int y0,int x1,int y1,int axis,float a,float b,float c){
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            put(depth,x,y,a*((x+.5f)/1280-1)+b*((y+.5f)/747-1)+c,0,0,0);
            put(motion,x,y,0,axis,SHEET_TAG,DARK_UV2);
        }
    }

    // A single native 4x4 job. Check both an empty atlas and a hit behind the
    // receiver before supplying the display ray at the measured reverse depth.
    private static float dollyDetail(int atlas,int x,int y,float z,float r,float g,float b,int channel){
        glClearTexImage(atlas,0,GL_RGBA,GL_FLOAT,new float[4]);
        float coarse=directAt(x,y)[channel];
        int row=1493-y,cellY=(int)((row+.5)*374/1494),cell=cellY*640+x/4;
        float[] pointer=new float[4];pointer[cell%4]=1;
        put(atlas,cell/4%640,cell/4/640,pointer);
        int first=(int)Math.ceil(cellY*1494./374-.5);
        int offset=(row-first)*4+x%4;
        double vx=1.3629959*((x+.5)/1280-1),vy=.7954358*((y+.5)/747-1);
        float distance=(float)(Math.sqrt(vx*vx+vy*vy+1)/(19.999512*z+.00048828125));
        // The atlas header ends halfway through row 93 (640*374 / 4 texels).
        put(atlas,320+offset,93,r,g,b,distance+1);
        assertEquals(coarse,directAt(x,y)[channel],1e-5,"foreign display hit at "+x+","+y);
        put(atlas,320+offset,93,r,g,b,distance);
        float result=directAt(x,y)[channel];
        assertEquals(new float[]{r,g,b}[channel],result,1e-5,"display hit at "+x+","+y);
        glClearTexImage(atlas,0,GL_RGBA,GL_FLOAT,new float[4]);
        assertEquals(coarse,directAt(x,y)[channel],1e-5,"removed display hit");
        return result;
    }

    @Test void movingPastAProjectedLampEdgeAndSparseSurfaces(){
        withReceiver(true,9,()->{
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            dollyCamera(179.80300463,114.26108638,183.3498148);
            dollyPatch(depth,motion,1237,1020,1243,1025,1023,.0004859794f,.0003020736f,.0009202646f);
            put(depth,1243,1024,.00101862208f,0,0,0);put(depth,1240,1024,.00101748307f,0,0,0);
            put(planes,310,117,.0004859794f,.0003020736f,.0009202646f,.0010181051f);
            put(planes,310,118,.0004859794f,.0003020736f,.0009202646f,.0010164897f);
            put(planes,309,117,.0004859794f,.0003020736f,.0009202646f,.0010165863f);
            put(planes,309,118,.0004859794f,.0003020736f,.0009202647f,.0010149712f);
            put(gain,310,117,1.028f,1.158f,.981f,1);put(gain,310,118,.145f,.157f,.19f,1);
            put(gain,309,117,.999f,1.123f,.934f,1);put(gain,309,118,.992f,1.12f,.933f,1);
            glScissor(1240,1024,4,1);
            // Native pair: dark (310,118), lit (310,117). The projected edge
            // crosses the row between the two display centres.
            put(packets,310,117,1,-42,-2.1f,-2.1f);
            float lit=directAt(1240,1024)[0];
            float shade=directAt(1243,1024)[0];
            dollyCamera(177.04303551,110.90419634,175.46858015);
            put(depth,1133,925,.00073748385f,0,0,0);put(motion,1133,925,0,767,SHEET_TAG,DARK_UV2);
            put(planes,283,142,.0003852505f,.0002394629f,.0007244612f,.000737503f);
            put(gain,283,142,.977f,.98f,.988f,1);
            for(int q=281;q<=284;q++){
                put(planes,q,146,0,-.0026540621f,.0013168955f,.0007420853f);
                put(gain,q,146,.444f,.445f,.445f,1);
            }
            glScissor(1133,925,1,1);
            assertEquals(1,directAt(1133,925)[0],1e-5,"the wall and distant top cannot fill the rock");
            float rock=dollyDetail(atlas,1133,925,.00073748385f,.444f,.445f,.445f,0);
            dollyCamera(177.13503448,111.01609267,175.73128797);
            dollyPatch(depth,motion,1277,840,1279,845,-1525,-.0008074042f,.0003651824f,.0011176257f);
            put(depth,1279,842,.00116856419f,0,0,0);
            put(planes,319,162,-.0008074042f,.0003651824f,.0011176257f,.001166732f);
            put(planes,319,163,-.0008074043f,.0003651824f,.0011176259f,.0011647793f);
            put(gain,319,162,.274f,.288f,.332f,0);put(gain,319,163,.16f,.185f,.267f,0);
            glScissor(1279,842,1,1);
            assertEquals(1,directAt(1279,842)[0],1e-5,"unresolved coverage cannot shade grass");
            float grass=dollyDetail(atlas,1279,842,.00116856419f,.16f,.185f,.267f,0);
            System.out.println("DOLLY_ROUTE lit="+lit+" shade="+shade+" rock="+rock+" grass="+grass);
            assertAll(()->assertEquals(1.018f,lit,.05f),()->assertEquals(.144f,shade,.035f),
                    ()->assertEquals(.469f,rock,.05f),()->assertEquals(.161f,grass,.08f));
        });
    }

    @Test void coplanarStemKeepsTheBrightAndDarkRowsOnTheirOwnBlocks(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            int packet=plane("PenumbraSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1327,1012,1,2);
            // Two adjacent display centres on opposite sides of y=106. Both
            // coarse rows pass the same depth/normal test on the vertical face.
            dollyPatch(depth,motion,1325,1008,1330,1017,1023,.00055550056f,.00034528636f,.00105540454f);
            put(depth,1327,1013,.00119920272846f,0,0,0);
            put(depth,1327,1012,.00119874055963f,0,0,0);
            float[] z={.001200003317f,.001201739302f,.001198156853f,.001199892722f,.00119631039f};
            for(int k=0;k<z.length;k++)put(planes,331+k%2,119+k/2,.00055550056f,.00034528636f,.00105540454f,z[k]);
            put(planes,332,121,.00056954642f,.00035401696f,.00108270789f,.00122895639f);
            put(gain,331,119,.80078f,.86572f,.73730f,1);put(gain,332,119,.79102f,.85400f,.72363f,1);
            put(gain,331,120,.12402f,.14160f,.19275f,1);put(gain,332,120,.12238f,.13940f,.18884f,1);
            put(gain,331,121,.12695f,.14514f,.19934f,1);put(gain,332,121,.12878f,.14795f,.20471f,1);
            // The native directed pair starts at (331,120) and points up.
            float boundary=(1494-1013)*374f/1494-.5f;
            put(packet,331,120,-1,-39,0,-(3+boundary-120));
            float bright=directAt(1327,1013)[0],dark=directAt(1327,1012)[0];
            // A diagonal crossing inside the same footprint is not a row boundary.
            put(packet,331,120,0,0,0,0);
            put(gain,332,119,.12238f,.13940f,.18884f,1);
            float diagonal=directAt(1327,1013)[0];
            assertAll(()->assertEquals(.789f,bright,.025f,"upper stem face"),
                    ()->assertEquals(.124f,dark,.015f,"lower stem face"),
                    ()->assertEquals(.214f,diagonal,.003f,"keep the diagonal interpolation"));
        });
    }

    @Test void aPartialStemRowNeedsTwoInteriorWitnesses(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int packet=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1312,1012,22,2);
            dollyPatch(depth,motion,1312,1012,1334,1017,1023,.00055550056f,.00034528636f,.00105540454f);
            put(depth,1312,1013,.001192693366f,0,0,0);put(depth,1333,1012,.001201344305f,0,0,0);
            // One column misses at the left silhouette; at the right a ledge
            // hides both lower taps and the adjacent lit face stays visible.
            put(planes,327,119,.002371036f,.00024838743f,.00075237104f,.00089760078f);
            put(planes,327,120,.002371036f,.0002483874f,.00075237098f,.00089627237f);
            put(planes,328,119,.00055550056f,.00034528636f,.00105540454f,.00119479548f);
            put(planes,328,120,.00055550056f,.00034528636f,.00105540454f,.00119294901f);
            put(gain,328,119,.83008f,.89844f,.78906f,1);put(gain,328,120,.13000f,.14844f,.20752f,1);
            put(planes,332,120,.0005555005f,.00034528633f,.00105540454f,.00119989272f);
            put(planes,333,120,.00055550056f,.00034528636f,.00105540454f,.00120162871f);
            put(planes,332,121,.00056954642f,.00035401696f,.00108270789f,.00122895639f);
            put(planes,333,121,.00056954654f,.00035401701f,.00108270801f,.00123073638f);
            put(gain,332,120,.12299f,.13940f,.19031f,1);put(gain,333,120,.76953f,.82422f,.70605f,1);
            float[] z={.00119826745f,.00120000332f,.00119642098f,.00119815685f};
            for(int k=0;k<4;k++)put(planes,330+k%2,119+k/2,.00055550056f,.00034528636f,.00105540454f,z[k]);
            put(gain,330,119,.80957f,.87305f,.75781f,1);put(gain,331,119,.79980f,.86084f,.74365f,1);
            put(gain,330,120,.12634f,.14380f,.19849f,1);put(gain,331,120,.12469f,.14160f,.19434f,1);
            float boundary=(1494-1013)*374f/1494-.5f;
            put(packet,328,120,-1,-39,0,-(3+boundary-120));
            // From (332,120) to the adjacent lit face on the right.
            put(packet,333,120,1,-11,3,0);
            float left=directAt(1312,1013)[0],right=directAt(1333,1012)[0];
            put(planes,330,120,0,0,0,0);
            assertEquals(left,directAt(1312,1013)[0],1e-5,"a distant tap cannot certify the edge");
            put(packet,328,120,0,0,0,0);
            float missing=directAt(1312,1013)[0];
            put(packet,328,120,-1,-39,0,-(3+boundary-120));
            put(planes,328,119,0,0,0,0);
            assertEquals(.130f,directAt(1312,1013)[0],.001,"a pair needs both local witnesses");
            assertAll(()->assertEquals(.830f,left,.035f,"lit left rim"),
                    ()->assertEquals(.123f,right,.015f,"shadow below right ledge"),
                    ()->assertEquals(.280f,missing,.006f,"an unmarked column cannot establish the boundary"));
        });
    }

    @Test void foregroundTopPacketDoesNotVetoTheHiddenVerticalRow(){
        withReceiver(true,9,()->{
            dollyCamera(176.62904014,110.40066283,174.28639495);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int packet=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1331,1014,1,1);
            dollyPatch(depth,motion,1329,1014,1334,1017,1023,.000559123f,.000347538f,.0010624462f);
            dollyPatch(depth,motion,1329,1011,1334,1013,767,0,-.008385691f,.004213547f);
            put(depth,1331,1014,.00120939431f,0,0,0);
            // Frame 78: the lower right pair lands on the top of a protruding block.
            float[] z={.00120624085f,.00120798789f,.00120973517f,.00121148268f,.00120438240f,.00120612932f};
            for(int k=0;k<6;k++)put(planes,330+k%4,119+k/4,.000559123f,.000347538f,.0010624462f,z[k]);
            for(int x=332;x<=333;x++){
                put(planes,x,120,0,-.008385691f,.004213547f,.0012314697f);
                put(packet,x,120,-1,0,0,0);
            }
            put(gain,330,119,.80615f,.87305f,.75244f,1);put(gain,331,119,.79639f,.86084f,.73730f,1);
            put(gain,332,119,.78711f,.84912f,.72266f,1);put(gain,333,119,.77930f,.83936f,.71045f,1);
            put(gain,330,120,.12793f,.14575f,.20166f,1);put(gain,331,120,.12622f,.14355f,.19714f,1);
            put(gain,332,120,.11774f,.13257f,.17627f,1);put(gain,333,120,.11584f,.12988f,.17114f,1);
            float coarse=directAt(1331,1014)[0];
            float ledge=dollyDetail(atlas,1331,1014,.00120939431f,.12622f,.14355f,.19714f,0);
            put(packet,332,120,0,0,0,0);
            float control=dollyDetail(atlas,1331,1014,.00120939431f,.12622f,.14355f,.19714f,0);
            put(packet,332,119,-1,0,0,0);
            float owned=directAt(1331,1014)[0];
            assertAll(()->assertEquals(.127f,control,.003f),()->assertEquals(control,ledge,.001f,"foreign top packet"),
                    ()->assertEquals(coarse,owned,1e-5,"a foreign packet cannot alter wall support"),
                    ()->assertEquals(.784f,owned,.003f,"keep actual wall evidence"));
        });
    }

    @Test void pointOpaqueForegroundThroughAFilteredGrassGap(){
        withReceiver(true,9,()->{
            dollyCamera(179.11301235,113.42186387,181.37950614);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1298,833,2,1);
            float a=-.000711720146f,b=.000321905274f,c=.000982284662f;
            for(int y=832;y<=838;y++)for(int x=1297;x<=1303;x++){
                put(depth,x,y,a*((x+.5f)/1280-1)+b*((y+.5f)/747-1)+c,0,0,0);
                put(motion,x,y,0,-1243,SHEET_TAG,DARK_UV2);
            }
            put(depth,1299,833,.001008716878f,0,0,0);put(motion,1299,833,0,-1243,SHEET_TAG,DARK_UV2);
            for(int y=832;y<=833;y++){
                put(depth,1298,y,.00310537545f*(1298.5f/1280-1)+.000325316127f*((y+.5f)/747-1)+.000992951449f,0,0,0);
                put(motion,1298,y,0,-1462,SHEET_TAG,DARK_UV2);
            }
            put(depth,1298,833,.001075506443f,0,0,0);
            put(planes,323,164,-.000711720146f,.000321905274f,.000982284662f,.001013232046f);
            put(gain,323,164,.1817627f,.20861816f,.29614258f,0);
            put(planes,324,165,.00310537545f,.000325316127f,.000992951449f,.001074023545f);
            put(gain,324,165,1.23046875f,1.05664062f,.72705078f,.25097656f);
            assertEquals(1f,directAt(1299,833)[0],.001f,"no local background evidence yet");
            for(int y=164;y<=165;y++)for(int x=324;x<=325;x++){
                if(x==324&&y==165)continue; // foreground ray
                put(planes,x,y,a,b,c,a*((x+.5f)/320-1)+b*(1-(y+.5f)/187)+c);
                put(gain,x,y,.1817627f,.20861816f,.29614258f,.25097656f);
            }
            float clear=directAt(1299,833)[0],front=directAt(1298,833)[0];
            put(motion,1298,833,2,-1462,SHEET_TAG,DARK_UV2);
            float masked=directAt(1299,833)[0],still=directAt(1298,833)[0];
            put(planes,324,165,0,0,0,0);
            float missing=directAt(1299,833)[0];
            put(motion,1299,833,2,-1243,SHEET_TAG,DARK_UV2);
            float gap=directAt(1299,833)[0];
            assertAll(()->assertEquals(clear,masked,.001f,"an adjacent gap cannot erase the visible background"),
                    ()->assertEquals(.18176f,clear,.002f),()->assertEquals(.18176f,missing,.002f),
                    ()->assertEquals(1.23046875f,front,.001f,"foreground keeps its own light"),
                    ()->assertEquals(1f,still,.001f,"the gap cannot inherit the foreground sample"),
                    ()->assertEquals(1f,gap,.001f,"the gap cannot inherit the background sample"));
        });
    }

    @Test void crossedGrassNeedsCorroborationBeforeReplacingAnOccludedTap(){
        withReceiver(true,9,()->{
            dollyCamera(177.77902727,111.79936701,177.57024272);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1306,822,4,11);
            float a=-.000908960414f,b=.000411115412f,c=.001261272817f;
            for(int y=820;y<=834;y++)for(int x=1305;x<=1311;x++){
                put(depth,x,y,a*((x+.5f)/1280-1)+b*((y+.5f)/747-1)+c,0,0,0);
                put(motion,x,y,0,-1279,SHEET_TAG,DARK_UV2);
            }
            put(depth,1309,832,.00128737965f,0,0,0);
            put(planes,326,168,a,b,c,.001283481368f);
            put(gain,326,168,.18347168f,.203125f,.27368164f,0);
            float[] front={.00128551526f,.00128837547f,.00128602877f,.00128888874f};
            for(int k=0;k<front.length;k++){
                put(depth,1305+k%2,820+k/2,front[k],0,0,0);
                put(motion,1305+k%2,820+k/2,0,-1535,SHEET_TAG,DARK_UV2);
            }
            put(planes,323,167,a,b,c,.001294201473f);
            put(gain,323,167,1.19433594f,1.01757813f,.56884766f,.25097656f);
            assertEquals(1f,directAt(1309,832)[0],.001f,"remote samples cannot fill a missing local tap");
            float hit=a*(327.5f/320-1)+b*(1-165.5f/187)+c;
            put(planes,327,165,a,b,c,hit);
            put(gain,327,165,.18347168f,.203125f,.27368164f,.25097656f);
            float alone=directAt(1309,832)[0];
            // The single rejected witness has perfect plane support. It must not
            // boost the confidence of the marginal observation it did not replace.
            float residual=.8f*(.00128737965f*2.e-4f+(Math.abs(a)/1280+Math.abs(b)/747)/128);
            put(planes,327,165,a,b,c+residual,hit+residual);
            float disputed=directAt(1309,832)[0];
            put(planes,323,167,0,0,0,0);
            float uncontested=directAt(1309,832)[0];
            assertTrue(uncontested>.25f&&uncontested<.95f,"fixture needs fractional confidence: "+uncontested);
            assertEquals(uncontested,disputed,.001f,"a rejected neighbour is not additional support");
            put(planes,327,165,a,b,c,hit);
            put(planes,323,167,a,b,c,.001294201473f);
            put(planes,323,169,a,b,c,.00128980f);
            put(planes,324,169,a,b,c,.001286964049f);
            put(planes,325,169,a,b,c,.001284123398f);
            put(gain,323,169,1.15918f,.987305f,.560547f,.25097656f);
            put(gain,324,169,1.15723f,.984863f,.560059f,.25097656f);
            put(gain,325,169,.18347168f,.203125f,.27368164f,.25097656f);
            float mixed=directAt(1309,832)[0];
            put(gain,325,169,1.15430f,.982910f,.559082f,.25097656f);
            float hidden=directAt(1309,832)[0];
            // Probe the recorded crossing from the adjacent footprint. Even a
            // valid moving ray needs an unbroken raster path through the crossing.
            put(gain,326,168,.18347168f,.203125f,.27368164f,.25097656f);
            assertEquals(1f,directAt(1306,822)[0],.001f,"crossed grass blocks the tap");
            put(depth,1305,820,a*(1305.5f/1280f-1f)+b*(820.5f/747f-1f)+c,0,0,0);
            put(motion,1305,820,0,-1279,SHEET_TAG,DARK_UV2);
            assertEquals(1f,directAt(1306,822)[0],.001f,"one witness off the path is not enough");
            for(int y=820;y<=821;y++)for(int x=1305;x<=1306;x++){
                put(depth,x,y,a*((x+.5f)/1280-1)+b*((y+.5f)/747-1)+c,0,0,0);
                put(motion,x,y,0,-1279,SHEET_TAG,DARK_UV2);
            }
            float visible=directAt(1306,822)[0];
            assertAll(()->assertEquals(alone,hidden,.005f,"distant bright rays cannot replace local evidence"),
                    ()->assertEquals(.18347f,alone,.002f),()->assertEquals(.18347f,mixed,.002f),
                    ()->assertEquals(.18347f,visible,.002f));
        });
    }

    @Test void movingAcrossThePenumbraOfAnIsolatedTorchPost(){
        withReceiver(true,9,()->{
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            int packets=plane("PenumbraSampler",640,374,-1,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1058,624,3,2);
            dollyCamera(176.95103654,110.7923,175.20587233);
            dollyPatch(depth,motion,1057,620,1063,630,767,0,-.004197151866f,.002096742159f);
            put(depth,1060,625,.002779413713f,0,0,0);
            float[] first={.00273641525f,.00275885989f,.00278130453f,.00280374894f};
            for(int y=215;y<=218;y++)for(int x=263;x<=266;x++){
                if((x==263&&y==215)||(x==266&&y==218))continue;
                put(planes,x,y,0,-.004197151866f,.002096742159f,first[y-215]);
                if(y==218||(x==266&&y==217))put(gain,x,y,1.09961f,.90088f,.42920f,1);
                else put(gain,x,y,.10907f,.12054f,.15283f,1);
            }
            // First frame: the whole local footprint is dark. Resolve a native
            // display ray with one of eight source samples visible at the edge.
            assertEquals(.10907f,directAt(1060,625)[0],.001f);
            float a=dollyDetail(atlas,1060,625,.002779413713f,(7*.10907f+1.09961f)/8,
                    (7*.12054f+.90088f)/8,(7*.15283f+.42920f)/8,0);
            dollyCamera(176.90503705,110.73635183,175.07451842);
            dollyPatch(depth,motion,1057,620,1063,630,767,0,-.004224029835f,.002110325964f);
            put(depth,1058,624,.002803021576f,0,0,0);
            float[] second={.00277668377f,.00279927230f,.00282186037f};
            for(int y=216;y<=218;y++)for(int x=263;x<=266;x++){
                if(x==266&&y==218)continue;
                put(planes,x,y,0,-.004224029835f,.002110325964f,second[y-216]);
                if(y==218||(y==217&&x>=265))put(gain,x,y,1.09961f,.90088f,.42920f,1);
                else put(gain,x,y,.10907f,.12054f,.15283f,1);
            }
            // Second frame: the dark and lit ends now straddle the footprint.
            // A boundary 7/8 of the way across the pixel leaves 1/8 illuminated.
            put(packets,264,217,-1,-12,3-7/32f,0);
            float b=directAt(1058,624)[0];
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[4]);
            float unmarked=directAt(1058,624)[0];
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[]{-1,0,0,0});
            put(packets,264,217,-1,-12,3-7/32f,0);
            glClearTexImage(gain,0,GL_RGBA,GL_FLOAT,new float[]{.10907f,.12054f,.15283f,1});
            float noLight=directAt(1058,624)[0];
            assertAll(()->assertEquals(.258f,a,.17f),()->assertEquals(.230f,b,.17f),
                    ()->assertEquals(a,b,.05f,"same shadow across coarse cell change"),
                    ()->assertEquals(.377f,unmarked,.003f),()->assertEquals(.10907f,noLight,.001f));
        });
    }

    @Test void postPenumbraSurvivesAnAnchorBeyondTheBase(){
        withReceiver(true,9,()->{
            dollyCamera(176.90503705,110.73635183,175.07451842);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,767,SHEET_TAG,DARK_UV2);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            int packets=plane("PenumbraSampler",640,374,-1,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1070,643,1,1);
            dollyPatch(depth,motion,1066,638,1074,643,767,0,-.00422403f,.002110326f);
            dollyPatch(depth,motion,1070,644,1074,646,767,0,-.003995367f,.001994764f);
            put(depth,1070,643,.0026955858f,0,0,0);
            // Frame 72: the anchor at (267,212) is below the cobble top.
            for(int x=266;x<=269;x++){
                put(planes,x,212,0,-.003995367f,.001994764f,.002539587f);
                for(int y=213;y<=214;y++){
                    put(planes,x,y,0,-.00422403f,.002110326f,y==213?.002708918f:.002731507f);
                    if(x>=268+y-213)put(gain,x,y,1.098633f,.905762f,.434326f,1);
                    else put(gain,x,y,.108582f,.120544f,.152832f,1);
                }
            }
            put(planes,266,212,0,-.004224029f,.0021103255f,.0026863294f);
            put(gain,266,212,1.098633f,.905762f,.434326f,1);
            float coarse=directAt(1070,643)[0];
            float beyond=dollyDetail(atlas,1070,643,.0026955858f,1.098633f,.905762f,.434326f,0);
            put(packets,267,212,0,0,0,0);
            assertEquals(coarse,directAt(1070,643)[0],1e-5,"the lower wall has no say on the top");
            float wall=dollyDetail(atlas,1070,643,.0026955858f,1.098633f,.905762f,.434326f,0);
            put(packets,267,213,0,0,0,0);
            float conflicting=directAt(1070,643)[0];
            assertAll(()->assertEquals(1.05273f,beyond,.05f,"post edge next to a drop"),
                    ()->assertEquals(1.05273f,wall,.05f,"foreign wall packet"),
                    ()->assertEquals(.23234f,conflicting,.001f,"reject inconsistent same-face packet"));
        });
    }

    @Test void aGrazingShelfKeepsTheLanternShadowAndItsLitRim(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1340,1009,10,3);
            put(depth,1340,1011,.00121285475f,0,0,0);put(motion,1340,1011,0,767,SHEET_TAG,DARK_UV2);
            put(depth,1349,1009,.00123474596f,0,0,0);put(motion,1349,1009,0,767,SHEET_TAG,DARK_UV2);
            put(depth,1345,1024,.00121209957f,0,0,0);put(depth,1345,1018,.00120932609f,0,0,0);
            // The entire upper surface misses the grid. Only the right side
            // of this block supplies both lit and shadowed rays in frame 76.
            put(planes,337,122,-.00599955f,.00045733468f,.001405815f,.0012354584f);
            put(planes,338,121,-.00599955f,.00045733468f,.001405815f,.0012191550f);
            put(planes,338,122,-.00599955f,.00045733459f,.001405815f,.0012167092f);
            put(gain,337,122,1.10254f,.81396f,.45947f,1);put(gain,338,121,1.08398f,.80469f,.42090f,1);
            put(gain,338,122,.10535f,.11609f,.14380f,1);
            assertEquals(1,directAt(1340,1011)[0],1e-5,"do not borrow the side's shadow");
            assertEquals(1,directAt(1349,1009)[0],1e-5,"do not borrow the side's light");
            float dark=dollyDetail(atlas,1340,1011,.00121285475f,.10535f,.11609f,.14380f,0);
            float bright=dollyDetail(atlas,1349,1009,.00123474596f,1.10254f,.81396f,.45947f,0);
            glBindTextureUnit(DisplayShaderLayout.samplerSlot("InSampler"),plane(null,640,374,1,1,1,0));
            float removed=directAt(1340,1011)[0];
            glBindTextureUnit(DisplayShaderLayout.samplerSlot("InSampler"),gain);
            put(depth,1345,1024,.00127f,0,0,0);
            put(depth,1340,1011,.00127f,0,0,0);
            float hidden=directAt(1340,1011)[0];
            assertAll(()->assertEquals(.14966f,dark,.05f),()->assertEquals(1.09961f,bright,.05f),
                    ()->assertEquals(1f,removed,1.e-5f),()->assertEquals(1f,hidden,1.e-5f));
        });
    }

    @Test void aMissingTopSampleUsesOnlyTheVisibleRecessWall(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1347,1011,1,1);
            // Route frame 76: every coarse ray missed the stem's narrow top.
            // The rear wall is dark above the seam, but the bottom row mixes gains.
            put(depth,1347,1011,.0012128582f,0,0,0);put(motion,1347,1011,0,767,SHEET_TAG,DARK_UV2);
            put(depth,1348,1015,.0012092416f,0,0,0);put(depth,1348,1020,.0012115528f,0,0,0);
            float[] z={.001210529474f,.001212265342f,.00120868301f,.001210418995f,.001206836663f,.001208572648f};
            for(int k=0;k<z.length;k++){
                int x=336+k%2,y=118+k/2;
                put(planes,x,y,.0005555005628f,.0003452863602f,.001055404544f,z[k]);
                if(k==4)put(gain,x,y,.6025391f,.6342773f,.5283203f,1);
                else if(k%2==0)put(gain,x,y,.11346436f,.1262207f,.1628418f,1);
                else put(gain,x,y,.11083984f,.1227417f,.15625f,1);
            }
            assertEquals(1f,directAt(1347,1011)[0],1e-5,"wall rays cannot stand in for the missing top");
            assertEquals(.107f,dollyDetail(atlas,1347,1011,.0012128582f,.11083984f,.1227417f,.15625f,0),
                    .012f,"a display hit recovers the shadow on the top");
            put(depth,1348,1015,.00127f,0,0,0);
            assertEquals(1f,directAt(1347,1011)[0],1e-5f,"a foreground hit hides the wall foot");
        });
    }

    @Test void untaggedLampAndMushroomKeepTheirOwnLightAtQuarterScale(){
        withReceiver(true,9,()->{
            // Dolly frame 935: the last lamp pixel and the first mushroom pixel
            // share a plane and a fitted edge. The contour attachment has no tag.
            dollyCamera(180.217,114.76461989,184.532);
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,SHEET_TAG,DARK_UV2);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int atlas=plane("DirectRefinementSampler",640,374,0,0,0,0);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1257,1023,1,2);
            dollyPatch(depth,motion,1253,1020,1259,1026,1023,.0004840766f,.0003008909f,.000916566f);
            for(int y=1020;y<=1023;y++)for(int x=1253;x<=1259;x++)put(motion,x,y,0,1023,payload(2),DARK_UV2);
            put(depth,1257,1024,.00101983326f,0,0,0);
            put(depth,1257,1023,.00101943046f,0,0,0);
            float[] z={.00101856166f,.00102007412f,.00101695245f,.00101846538f};
            for(int k=0;k<4;k++)put(planes,313+k%2,117+k/2,.0004840766f,.0003008909f,.000916566f,z[k]);
            for(int x=313;x<=314;x++)put(gain,x,117,.98730469f,1,.86328125f,1);
            put(gain,313,118,.10650635f,.11358643f,.13049316f,1);
            put(gain,314,118,.10180664f,.10760498f,.12109375f,1);
            float lamp=directAt(1257,1024)[0];
            // The cap owns less than a third of the bilinear footprint. Its
            // coarse gain must darken the pixel without importing lamp light.
            float partial=directAt(1257,1023)[0];
            assertTrue(partial>.10651f&&partial<.4f,"partial cap support: "+partial);
            put(gain,314,117,2,2,2,1);
            assertEquals(partial,directAt(1257,1023)[0],1e-5,"other sprite on the same plane");
            float cap=dollyDetail(atlas,1257,1023,.00101943046f,.10180664f,.10760498f,.12109375f,0);
            System.out.println("DOLLY_BOUNDARY lamp="+lamp+" cap="+cap);
            // A cast shadow crosses a cobblestone/tuff boundary next to the path.
            dollyPatch(depth,motion,1125,668,1131,674,767,0,-.002891007f,.001436643f);
            put(depth,1129,669,.00173658086f,0,0,0);
            for(int x=281;x<=282;x++){
                put(planes,x,205,0,-.002891007f,.001436643f,.001722652f);
                put(planes,x,206,0,-.002891007f,.001436643f,.001738111f);
                put(gain,x,205,.10760498f,.118774414f,.1508789f,1);
                put(gain,x,206,1.1025391f,.90283203f,.43798828f,1);
            }
            glScissor(1129,669,1,1);
            put(packets,282,206,1,-27,0,3.5f);
            float road=directAt(1129,669)[0];
            // A thin rod has one low-weight sample on its own face, not a white hole.
            dollyPatch(depth,motion,1409,992,1411,996,1023,.0006832088f,.0004246668f,.0013036523f);
            put(depth,1411,996,.00151568081f,0,0,0);
            put(planes,352,125,.0006832088f,.0004246668f,.0013036523f,.0015127038f);
            put(gain,352,125,1,.93310547f,.7060547f,1);
            glScissor(1411,996,1,1);
            float weak=directAt(1411,996)[2];
            assertTrue(weak>.70606f&&weak<1,"thin rod has weak but nonzero coarse support: "+weak);
            float rod=dollyDetail(atlas,1411,996,.00151568081f,1,.93310547f,.7060547f,2);
            put(depth,1161,921,.00061259622f,0,0,0);put(motion,1161,921,0,511,SHEET_TAG,DARK_UV2);
            for(int x=290;x<=291;x++){
                put(planes,x,143,0,-.0023408507f,.0011586046f,.0006140753f);
                put(gain,x,143,.451f,.451f,.451f,1);
            }
            glScissor(1161,921,1,1);
            float carpet=directAt(1161,921)[0];
            // The perpendicular wall also passes the depth test at the rim.
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.17100051f,.70867172f,.40064609f});
            dollyPatch(depth,motion,1377,983,1382,986,1023,.0004752055f,.0002953768f,.0008993216f);
            put(depth,1381,983,.00103052054f,0,0,0);
            put(planes,344,127,.0004752055f,.0002953768f,.0008993216f,.001029688f);
            put(planes,345,127,-.0057578892f,.0004389133f,.0013482055f,.0010290281f);
            put(gain,344,127,.10900879f,.119262695f,.1472168f,1);
            put(gain,345,127,.9921875f,1.1416016f,.9589844f,1);
            glScissor(1381,983,1,1);
            float rimBase=directAt(1381,983)[0];
            put(planes,345,127,0,0,0,0);
            assertEquals(rimBase,directAt(1381,983)[0],1e-5,"perpendicular wall is not support");
            float rim=dollyDetail(atlas,1381,983,.00103052054f,.10900879f,.119262695f,.1472168f,0);
            // A button rises above the top of the wood. The nearest top-face
            // sample is outside its shadow, unlike the two button contacts.
            put(depth,1371,916,.00150739471f,0,0,0);put(motion,1371,916,0,767,SHEET_TAG,DARK_UV2);
            put(planes,342,144,.0007102748f,.0004414905f,.0013562652f,.0015065451f);
            put(planes,343,144,.0007102748f,.0004414905f,.0013562652f,.0015087647f);
            put(planes,341,144,0,-.0055007315f,.002755545f,.001505379f);
            put(gain,342,144,.13977051f,.1607666f,.22729492f,1);
            put(gain,343,144,.13684082f,.15698242f,.22070312f,1);
            put(gain,341,144,1.0996094f,1.0625f,.9848633f,1);
            glScissor(1371,916,1,1);
            assertEquals(1,directAt(1371,916)[0],1e-5,"no same-face contact ray");
            float button=dollyDetail(atlas,1371,916,.00150739471f,.13977051f,.1607666f,.22729492f,0);
            put(depth,1185,978,.00080389885f,0,0,0);put(motion,1185,978,0,767,SHEET_TAG,DARK_UV2);
            put(planes,296,128,.0003993757f,.0002482428f,.0007519186f,.0008002483f);
            put(planes,297,128,.0003993758f,.0002482428f,.0007519188f,.0008014965f);
            put(planes,297,129,0,-.0042374553f,.0021171109f,.0008141502f);
            put(gain,297,129,.631f,.633f,.594f,1);
            glScissor(1185,978,1,1);
            assertEquals(1,directAt(1185,978)[0],1e-5,"the outer shelf ray is not in this footprint");
            float shelf=dollyDetail(atlas,1185,978,.00080389885f,.631f,.633f,.594f,0);
            System.out.println("DOLLY_DISTANT carpet="+carpet+" shelf="+shelf);
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.12500103f,.65272355f,.26929218f});
            put(depth,1172,1000,.00077609805f,0,0,0);
            put(planes,293,123,0,-.0048221545f,.0024126063f,.0007751366f);
            put(planes,293,124,0,-.0048221536f,.0024126056f,.0008009233f);
            put(gain,293,123,.59277344f,.57373047f,.54345703f,1);
            put(gain,293,124,.4951172f,.49780273f,.48950195f,1);
            glScissor(1172,1000,1,1);
            float distant=directAt(1172,1000)[0];
            put(depth,1269,1047,.0010172223f,0,0,0);put(motion,1269,1047,0,767,SHEET_TAG,DARK_UV2);
            put(planes,317,111,.0004765261f,.0002961977f,.0009018888f,.0010177537f);
            put(planes,317,110,.0004765261f,.0002961977f,.0009018887f,.0010193376f);
            put(gain,317,111,.10919189f,.12072754f,.15307617f,1);
            put(gain,317,110,.1105957f,.12261963f,.15649414f,1);
            glScissor(1269,1047,1,1);
            assertEquals(1,directAt(1269,1047)[0],1e-5,"the joint needs a top hit");
            float joint=dollyDetail(atlas,1269,1047,.0010172223f,.10919189f,.12072754f,.15307617f,0);
            System.out.println("DOLLY_RIM front="+rim+" rear="+distant+" rodBlue="+rod);
            // Frame 939: the shadow on terracotta is inside, not at, the block boundary.
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.03300206f,.54082722f,.00658436f});
            dollyPatch(depth,motion,1305,1071,1311,1074,1023,.000479189f,.000297853f,.000907065f);
            put(depth,1307,1072,.00104714814f,0,0,0);
            put(planes,326,105,.000479189f,.000297853f,.000907065f,.001046612f);
            put(planes,327,105,.000479189f,.000297853f,.000907065f,.001048109f);
            put(gain,326,105,1.0048828f,1.1464844f,.984375f,1);
            put(gain,327,105,.111816406f,.125f,.16357422f,1);
            glScissor(1307,1072,1,1);
            // The native pair goes left from the dark ray at (327,105).
            put(packets,326,105,1,-22,-3.5f,0);
            float wall=directAt(1307,1072)[0];
            put(depth,1240,1071,.00100640301f,0,0,0);put(motion,1240,1071,0,767,SHEET_TAG,DARK_UV2);
            put(planes,310,105,.0004692075f,.0002916486f,.0008876624f,.0010008417f);
            put(planes,311,105,.0004692075f,.0002916486f,.0008876624f,.001002308f);
            put(gain,310,105,.18457031f,.20666504f,.26953125f,1);
            put(gain,311,105,.18041992f,.20239258f,.26513672f,1);
            glScissor(1240,1071,1,1);
            assertEquals(1,directAt(1240,1071)[0],1e-5,"the wall does not extend onto the ledge");
            float ledge=dollyDetail(atlas,1240,1071,.00100640301f,.18457031f,.20666504f,.26953125f,0);
            System.out.println("DOLLY_CONTACT button="+button+" joint="+joint+" ledge="+ledge);
            System.out.println("DOLLY_CAST road="+road+" wall="+wall);
            // Pixel-aligned reference at the identical pose. Allow variation within each face.
            assertAll(()->assertEquals(.981934f,lamp,.025f,"lamp must remain lit"),
                    ()->assertEquals(1.f,carpet,.025f,"carpet rim must not inherit ground shade"),
                    ()->assertEquals(.539f,shelf,.11f,"top gain already measured on same plane"),
                    ()->assertEquals(.13574f,button,.025f,"button contact"),
                    ()->assertEquals(.110f,joint,.025f,"concave corner"),
                    ()->assertEquals(.1705f,ledge,.025f,"missing ledge"),
                    ()->assertEquals(.115f,rim,.025f,"red cap side must not illuminate front"),
                    ()->assertEquals(.991f,distant,.025f,"brown cap top must not shadow front"),
                    ()->assertEquals(.706f,rod,.025f,"rod must keep its measured blue channel"),
                    ()->assertEquals(1.0996094f,road,.11f,"cast shadow must cross the road joint"),
                    ()->assertEquals(1.0048828f,wall,.025f,"don't snap a shadow to the terracotta joint"),
                    ()->assertEquals(.10321f,cap,.025f,"neighbouring mushroom must remain in shadow"));
        });
    }

    @Test void coplanarEmitterDoesNotLightTheAdjacentReceiver(){
        withReceiver(true,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            int motion=texture("ReceiverMotionSampler",16,0,1023,SHEET_TAG,DARK_UV2);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,.1f,.1f,.1f,1);
            int packets=texture("PenumbraSampler",4,0,0,0,0);
            for(int x=1;x<=2;x++){
                glTextureSubImage2D(gain,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-7,x==1?.25f:-.25f,.25f});
            }
            float outside=direct(6);
            // The emitting sprite ends at row 8. Its interior cannot borrow
            // from the dark receiver even though their geometric planes agree.
            for(int y=8;y<=10;y++)for(int x=5;x<=10;x++)put(motion,x,y,0,1023,payload(2),DARK_UV2);
            float inside=direct(8);
            glClearTexImage(motion,0,GL_RGBA,GL_FLOAT,new float[]{0,1023,SHEET_TAG,DARK_UV2});
            // Move the query toward the corner while remaining outside the luminous face.
            put(packets,2,1,0,-7,-.5f,.25f);
            float corner=direct(6);
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[4]);
            glTextureSubImage2D(gain,0,1,0,1,1,GL_RGBA,GL_FLOAT,new float[]{.1f,.1f,.1f,1});
            glTextureSubImage2D(gain,0,3,0,1,1,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            float ordinary=direct(6);
            glTextureSubImage2D(packets,0,3,0,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-7,.25f,.25f});
            float emitterInOuterRing=direct(6);
            assertEquals(.2125f,ordinary,1e-5,"ordinary untagged transition");
            assertAll(()->assertEquals(1,inside,1e-5,"inside emitter"),
                    ()->assertEquals(.1f,outside,1e-5,"outside emitter, no fitted line"),
                    ()->assertEquals(.1f,corner,1e-5,"outside emitter, intersecting lines"),
                    ()->assertEquals(ordinary,emitterInOuterRing,1e-5,"a coplanar emitter is not outer-ring receiver support"));
        });
    }

    @Test void packedReceiverUsesOnlyItsOwnSiteAndPreservesRealShadows(){
        withReceiver(false,9,()->{
            texture("ReceiverPlaneSampler",3,0,0,.02f,.02f);
            int primary=texture("InSampler",3,1,1,1,1);texture("IndirectSampler",3,0,0,0,1);
            int motion=texture("ReceiverMotionSampler",9,0,-1023,SHEET_TAG,payload(120<<7));
            int packet=texture("PenumbraSampler",3,0,0,0,0);
            int all=0x1249249; // All nine sites covered, at the low endpoint.
            float lit=probe(packet,16,16,all);
            assertEquals(16/15.5,lit,1e-5);
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"legitimate sun shadow");
            assertEquals(1./31,probe(packet,0,0,all),1e-5,"quantized zero retains the transfer floor");
            assertEquals(lit,probe(packet,16,16,all),1e-5,"valid exact coverage overrides coarse shade");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            glTextureSubImage2D(primary,0,1,1,1,1,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"do not override a measured shadow edge");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            assertEquals(12/15.5,probe(packet,12,12,all),1e-5,"exact evidence is independent of adjacent sites");
            assertEquals(10/15.5,probe(packet,10,16,7|(7<<6)|(1<<12)|(7<<18)|(7<<24)),1e-5,"isolated centre uses its own level");
            assertEquals(12/15.5,probe(packet,12,12,1<<12),1e-5,"sparse coverage is not a replicated centre");
            assertEquals(1./31,probe(packet,0,0,all),1e-5,"same floor on a bright coarse cell");
            assertEquals(2/15.5,probe(packet,2,2,all),1e-5,"dark endpoint remains dark");
            assertEquals(lit,probe(packet,0,16,all|(6<<12)),1e-5,"mixed packet");
            assertEquals(1./31,probe(packet,16,0,all|(6<<12)),1e-5,"reversed endpoints");
            for(int level=1;level<=7;level++){
                int codes=(all&~(7<<12))|(level<<12);
                assertEquals((9+level)/15.5,probe(packet,10,16,codes),1e-5,"coverage level "+level);
            }
            assertEquals(1,probe(packet,10,16,all&~(7<<12)),1e-5,"coverage hole uses primary evidence");
            glClearTexImage(motion,0,GL_RGBA,GL_FLOAT,new float[]{0,-1023,SHEET_TAG,DARK_UV2});
            assertEquals(2/15.5,probe(packet,2,2,all),1e-5,"a sheltered receiver may be dark");
        });
    }
}
