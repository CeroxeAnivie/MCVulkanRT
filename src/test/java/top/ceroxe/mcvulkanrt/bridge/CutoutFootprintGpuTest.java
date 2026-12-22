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
    private static int texture(String name,int side,float... rgba){
        int id=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(id,1,GL_RGBA32F,side,side);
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
        assertEquals(GL_NO_ERROR,glGetError());assertEquals(13f,result[3]);return result[0];
    }

    private static void withReceiver(boolean reconstruction,int side,Runnable test){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(9,9,"Cutout footprint",0,0);assertNotEquals(0,window);
        try {
            GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
            if(!RenderSystem.isOnRenderThread())RenderSystem.initRenderThread();
            int program=glCreateProgram();
            var defines=new ShaderDefines(Map.of("FLOAT_GAIN","1","DEBUG_SPECULAR","0","DIRECTIONAL_SPECULAR","0",
                    "OPTICAL_DIFFUSE","1","SHADOW_RECONSTRUCTION",reconstruction?"1":"0","SUN_PENUMBRA","1","RECEIVER_TRACE","2"),Set.of());
            for(var stage:ShaderType.values()){
                var id=Identifier.fromNamespaceAndPath("mcvulkanrt",stage==ShaderType.VERTEX?"core/screenquad":"core/terrain_shadow");
                try(var shader=PrecompiledDisplayShaders.loadOpenGl(id,stage,defines)){glAttachShader(program,shader.getShaderId());}
            }
            glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
            glUseProgram(program);glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture(null,side,0,0,0,0),0);glViewport(0,0,side,side);
            float[] frame=new float[52];for(int i=0;i<3;i++)for(int j=0;j<4;j++)frame[16*i+5*j]=1;
            frame[48]=.60f;
            int buffer=glCreateBuffers();glNamedBufferData(buffer,frame,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"),buffer);
            texture("DepthSampler",side,.02f,0,0,0);
            texture("DirectRefinementSampler",side,0,0,0,0);
            test.run();
        } finally { GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate(); }
    }

    private static float[] directAt(int x,int y){
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] result=new float[4];glReadPixels(x,y,1,1,GL_RGBA,GL_FLOAT,result);
        assertEquals(GL_NO_ERROR,glGetError());return result;
    }

    private static float direct(int y){return directAt(6,y)[0];}

    @Test void horizontalAndVerticalThinShadowUsePackedInteriorGain(){
        withReceiver(false,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,0,0);
            texture("IndirectSampler",4,0,0,0,0);
            texture("InSampler",4,1,1,1,1);
            int packets=texture("PenumbraSampler",4,1,0,0,0);
            float packed=Float.float16ToFloat((short)(0x400+12+31*(15+31*18)));
            for(int x=1;x<=2;x++)
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,271,-packed});
            float[] color=directAt(8,7);
            float darkWeight=3f/8f;
            assertArrayEquals(new float[]{1-.6f*darkWeight,1-.5f*darkWeight,1-.4f*darkWeight,14},color,1e-5f,"partially covered horizontal shadow");
            glTextureSubImage2D(packets,0,1,2,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,271,-packed});
            color=directAt(8,7);
            assertArrayEquals(new float[]{.4f,.5f,.6f,14},color,1e-5f,"both receiver rows shadowed");
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[]{1,0,0,0});
            for(int x=1;x<=2;x++)
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,-packed,271});
            color=directAt(8,7);
            assertArrayEquals(new float[]{.4f,.5f,.6f,14},color,1e-5f,"vertical dark run");
            for(float value:new float[]{-42624f,0f,-65504f}){
                for(int x=1;x<=2;x++)
                    glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,value,271});
                assertEquals(value==-42624f?213f/511f:1f,directAt(8,7)[0],1e-5f,"neutral or invalid payload "+value);
            }
        });
    }

    @Test void coplanarEmitterDoesNotLightTheAdjacentReceiver(){
        withReceiver(true,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,0,0);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,.1f,.1f,.1f,1);
            int packets=texture("PenumbraSampler",4,0,0,0,0);
            int lines=texture("ReconstructionSampler",4,0,0,0,0);
            for(int x=1;x<=2;x++){
                glTextureSubImage2D(gain,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-7,x==1?.25f:-.25f,.25f});
            }
            float inside=direct(8),outside=direct(6);
            // Two perpendicular fits meet near the corner of the luminous face.
            glTextureSubImage2D(lines,0,1,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1,0,.5f,.02f});
            glTextureSubImage2D(lines,0,2,1,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-1,.5f,.02f});
            float corner=direct(6);
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[4]);
            glClearTexImage(lines,0,GL_RGBA,GL_FLOAT,new float[4]);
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

    @Test void fullSkyRejectsImpossiblePacketEndpointsButKeepsCoverageAndRealShadows(){
        withReceiver(false,9,()->{
            texture("ReceiverPlaneSampler",3,0,0,.02f,.02f);
            int primary=texture("InSampler",3,1,1,1,1);texture("IndirectSampler",3,0,0,0,1);
            int motion=texture("ReceiverMotionSampler",9,0,-1281,0,0);
            int packet=texture("PenumbraSampler",3,0,0,0,0);
            int all=0x1249249; // All nine sites covered, at the low endpoint.
            float lit=probe(packet,16,16,all);
            assertEquals(16/15.5,lit,1e-5);
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"legitimate sun shadow");
            assertEquals(10/15.5,probe(packet,0,0,all),1e-5,"recover the shadow, not white");
            assertEquals(10/15.5,probe(packet,16,16,all),1e-5,"a replicated lit centre in a consistent shadow");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            glTextureSubImage2D(primary,0,1,1,1,1,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"do not override a measured shadow edge");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            assertEquals(lit,probe(packet,12,12,all),1e-5,"flat centre replication contradicts primary");
            assertEquals(lit,probe(packet,10,16,7|(7<<6)|(1<<12)|(7<<18)|(7<<24)),1e-5,"isolated centre on a supported flat plane");
            assertEquals(12/15.5,probe(packet,12,12,1<<12),1e-5,"sparse coverage is not a replicated centre");
            assertEquals(lit,probe(packet,0,0,all),1e-5,"zero packet on a sunlit blade");
            assertEquals(lit,probe(packet,2,2,all),1e-5,"nonzero outlier");
            assertEquals(lit,probe(packet,0,16,all|(6<<12)),1e-5,"mixed packet");
            assertEquals(lit,probe(packet,16,0,all|(6<<12)),1e-5,"reversed endpoints");
            assertEquals((10+6./9)/15.5,probe(packet,10,16,all|(6<<12)),1e-5,"valid subpixel edge");
            assertEquals(10/15.5,probe(packet,10,16,all&~(7<<12)),1e-5,"coverage hole");
            glClearTexImage(motion,0,GL_RGBA,GL_FLOAT,new float[]{0,-1535,0,0});
            assertEquals(2/15.5,probe(packet,2,2,all),1e-5,"a sheltered receiver may be dark");
        });
    }
}
