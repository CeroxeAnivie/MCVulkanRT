package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class ModelDiffuseReceiverGpuTest {
    private static ByteBuffer bytes(int size){return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());}
    private static void uniform(String name,ByteBuffer data){
        int buffer=glCreateBuffers();glNamedBufferData(buffer,data,GL_STATIC_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf(name),buffer);
    }
    private static int texture(int w,int h,ByteBuffer pixels){
        int id=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(id,1,GL_RGBA8,w,h);
        glTextureParameteri(id,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(id,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTextureSubImage2D(id,0,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,pixels);return id;
    }
    private static ByteBuffer transforms(int size){
        var m=bytes(size);
        for(int i=0;i<4;i++)m.putFloat(i*20,1);
        return m;
    }
    private static int[] draw(){
        glClearBufferfv(GL_COLOR,0,new float[]{0,0,0,0});glDrawArrays(GL_POINTS,0,1);
        var p=bytes(4);glReadPixels(0,0,1,1,GL_RGBA,GL_UNSIGNED_BYTE,p);
        assertEquals(GL_NO_ERROR,glGetError());return new int[]{p.get(0)&255,p.get(1)&255,p.get(2)&255,p.get(3)&255};
    }
    private static GlProgram link(RenderPipeline nativeDraw) throws Exception {
        var p=ModelDiffuseReceiver.variant(nativeDraw);assertNotNull(p);
        assertEquals(nativeDraw.getShaderDefines(),p.getShaderDefines());
        assertEquals(nativeDraw.getColorTargetState(),p.getColorTargetState());
        assertEquals(nativeDraw.getDepthStencilState(),p.getDepthStencilState());
        try(var v=PrecompiledDisplayShaders.loadOpenGl(p.getVertexShader(),ShaderType.VERTEX,p.getShaderDefines());
            var f=PrecompiledDisplayShaders.loadOpenGl(p.getFragmentShader(),ShaderType.FRAGMENT,p.getShaderDefines())){
            var program=GlProgram.link(v,f,p.getVertexFormatBindings(),"model lighting probe");
            PrecompiledDisplayShaders.setupOpenGlBindings(program,p.getBindGroupLayouts());return program;
        }
    }

    private long window;
    @BeforeEach void open(){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        window=GLFW.glfwCreateWindow(8,8,"Model receiver",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        if(!RenderSystem.isOnRenderThread())RenderSystem.initRenderThread();
    }
    @AfterEach void close(){GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}

    @Test void packagedModelLayersKeepTintTextureAndCoverageUnderAVisibleLamp() throws Exception {
            assertNull(ModelDiffuseReceiver.variant(RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE));
            assertNull(ModelDiffuseReceiver.variant(RenderPipelines.ENTITY_CUTOUT_DISSOLVE));
            assertNull(ModelDiffuseReceiver.variant(RenderPipelines.CUTOUT_TERRAIN)); // e.g. a baked brewing stand
            try(var pattern=link(RenderPipelines.BANNER_PATTERN);var cutout=link(RenderPipelines.ENTITY_CUTOUT);
                var armor=link(RenderPipelines.ARMOR_CUTOUT_NO_CULL);var solid=link(RenderPipelines.ENTITY_SOLID);
                var cull=link(RenderPipelines.ENTITY_CUTOUT_CULL)){
                glUseProgram(pattern.getProgramId());glBindVertexArray(glGenVertexArrays());
                glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());int target=texture(1,1,bytes(4));
                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);glViewport(0,0,1,1);
                var dynamic=transforms(160);for(int i=0;i<4;i++)dynamic.putFloat(64+4*i,1);
                uniform("Projection",transforms(64));uniform("DynamicTransforms",dynamic);uniform("Fog",bytes(64));
                uniform("Lighting",bytes(32));uniform("AtmosphereFrame",bytes(192));
                int tex=texture(1,1,bytes(4).putInt(0,-1));glBindTextureUnit(DisplayShaderLayout.samplerSlot("Sampler0"),tex);
                glBindTextureUnit(DisplayShaderLayout.samplerSlot("Sampler1"),tex);
                glBindTextureUnit(DisplayShaderLayout.samplerSlot("Sampler2"),texture(1,1,bytes(4).put(3,(byte)255)));
                glBindTextureUnit(DisplayShaderLayout.samplerSlot("SceneSampler"),texture(1,1,bytes(4)));
                int cells=texture(64,256,bytes(64*256*4));glBindTextureUnit(DisplayShaderLayout.samplerSlot("HistorySampler"),cells);
                glVertexAttrib3f(0,0,0,-.5f);glVertexAttrib4f(1,.5f,.25f,.125f,1);glVertexAttrib3f(5,0,0,1);
                glVertexAttribI2i(3,0,0);glVertexAttribI2i(4,0,0);
                var field=bytes(48+16*(32+1));field.putFloat(0,8.5f).putFloat(4,8.5f).putFloat(8,8.5f).putInt(32,1|1<<3);
                uniform("BounceFrame",field);assertArrayEquals(new int[]{0,0,0,255},draw(),"no incident light");
                int lamps=48;
                var sources=new PracticalLights();sources.offer(8,8,10,15,0xffffff,false);
                var nearby=new PracticalLights.Nearby();nearby.include(sources,0,0,0,8.5f,8.5f,8.5f);
                nearby.write(field,lamps); // Match the renderer's packing of nonempty light buckets.
                field.putInt(28,nearby.count);
                uniform("BounceFrame",field);int[] lit=draw();assertTrue(lit[0]>50);assertEquals(lit[0]/2.,lit[1],1);assertEquals(lit[1]/2.,lit[2],1);
                // Keep the distant point in clip space and its lamp in the same
                // relative position, beyond the old 32-block gate.
                uniform("Projection",transforms(64).putFloat(48,-40));
                glVertexAttrib3f(0,40,0,-.5f);field.putFloat(lamps,48.5f);
                uniform("BounceFrame",field);assertTrue(draw()[0]>50,"Distant entity lost a nearby local lamp");
                uniform("Projection",transforms(64));
                glVertexAttrib3f(0,0,0,-.5f);field.putFloat(lamps,8.5f);uniform("BounceFrame",field);
                glTextureSubImage2D(tex,0,0,0,1,1,GL_RGBA,GL_UNSIGNED_BYTE,bytes(4).putInt(0,0x80ffffff).put(0,(byte)64));
                int[] print=draw();assertEquals(lit[0]*64/255.,print[0],1);assertEquals(lit[1],print[1]);assertEquals(128,print[3]);
                // One opaque voxel between the light and cloth must remove direct light.
                glTextureSubImage2D(cells,0,8,8*16+9,1,1,GL_RGBA,GL_UNSIGNED_BYTE,bytes(4).putInt(0,0x00010101));
                assertArrayEquals(new int[]{0,0,0,128},draw());
                glUseProgram(cutout.getProgramId());glTextureSubImage2D(tex,0,0,0,1,1,GL_RGBA,GL_UNSIGNED_BYTE,bytes(4).putInt(0,0x00ffffff));
                assertArrayEquals(new int[]{0,0,0,0},draw(),"cutout remains transparent");
            }
    }

    @Test void bakedCutoutResolvesEachMaterialTexelWithTheSameCoarseLight(){
        int program=glCreateProgram();
        for(var stage:ShaderType.values()){
            var id=Identifier.fromNamespaceAndPath("mcvulkanrt",stage==ShaderType.VERTEX?"core/screenquad":"core/terrain_fill_resolve");
            try(var module=PrecompiledDisplayShaders.loadOpenGl(id,stage,ShaderDefines.EMPTY)){glAttachShader(program,module.getShaderId());}
        }
        glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
        glUseProgram(program);glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture(3,1,bytes(12)),0);glViewport(0,0,3,1);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("ReceiverMotionSampler"),texture(3,1,bytes(12)));
        // Constant world distance of one gives all covered pixels the exact same guide.
        uniform("AtmosphereFrame",bytes(192).putFloat(56,1).putFloat(60,1));
        uniform("BounceFrame",bytes(48+16*(32+1)));
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("InSampler"),texture(1,1,bytes(4).putInt(0,0xdf808080)));
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("DepthSampler"),texture(3,1,bytes(12).putInt(0,-1).putInt(4,-1)));
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("ReceiverMaterialSampler"),texture(3,1,bytes(12).putInt(4,0xff104080).putInt(8,-1)));
        glClearBufferfv(GL_COLOR,0,new float[]{0,0,0,0});glDrawArrays(GL_TRIANGLES,0,3);
        var pixels=bytes(12);glReadPixels(0,0,3,1,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
        assertEquals(0xff000000,pixels.getInt(0),"black texel must not acquire colour from its neighbour");
        // Unit incident gain uses the half-strength display shoulder .5*x/(1+x).
        assertEquals(43,pixels.get(4)&255,1);assertEquals(26,pixels.get(5)&255,1);assertEquals(8,pixels.get(6)&255,1);
        assertEquals(0,pixels.getInt(8),"no terrain depth at cutout hole");assertEquals(GL_NO_ERROR,glGetError());

        // One indirect light sample at x=2. An intermediate hole, material
        // change or different plane breaks support for x=0, not for x=4.
        int geometry=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(geometry,1,GL_RGBA16F,5,1);
        glTextureParameteri(geometry,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTextureParameteri(geometry,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("ReceiverMotionSampler"),geometry);
        uniform("AtmosphereFrame",transforms(192));
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture(5,1,bytes(20)),0);
        glViewport(0,0,5,1);
        var white=bytes(20);for(int x=0;x<5;x++)white.putInt(4*x,-1);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("ReceiverMaterialSampler"),texture(5,1,white));
        for(int test=0;test<5;test++){
            var depths=bytes(20);float[] sheets=new float[20];
            for(int x=0;x<5;x++){
                depths.putInt(x*4,x==1&&test==1?0:x==1&&test==2?0xff808080:-1);
                sheets[x*4+1]=1023;
                sheets[x*4+2]=Float.float16ToFloat((short)(x==1&&test==3?0x402:0x401));
            }
            glTextureSubImage2D(geometry,0,0,0,5,1,GL_RGBA,GL_FLOAT,sheets);
            glBindTextureUnit(DisplayShaderLayout.samplerSlot("DepthSampler"),texture(5,1,depths));
            uniform("BounceFrame",bytes(48+16*(32+1)).putFloat(12,test==4?1f:0f));
            glClearBufferfv(GL_COLOR,0,new float[4]);glDrawArrays(GL_TRIANGLES,0,3);
            pixels=bytes(20);glReadPixels(0,0,5,1,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
            assertEquals(test==0?64:0,pixels.get(0)&255,1,"left test="+test);
            assertEquals(test==4?0:64,pixels.get(16)&255,1,"right test="+test);
            assertEquals(GL_NO_ERROR,glGetError());
        }
    }
}
