package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import com.mojang.blaze3d.shaders.ShaderType;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import top.ceroxe.mcvulkanrt.bridge.ShadowPresenter;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL33.*;

@Tag("native")
class NativeCompositeBarrierGpuTest {
    private static int shader(int type,String text){
        int id=glCreateShader(type);glShaderSource(id,text);glCompileShader(id);
        assertEquals(GL_TRUE,glGetShaderi(id,GL_COMPILE_STATUS),glGetShaderInfoLog(id));return id;
    }
    private static int texture(int w,int h,ByteBuffer pixels){
        int id=glGenTextures();glBindTexture(GL_TEXTURE_2D,id);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels);parameters();return id;
    }
    private static void parameters(){glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);}
    private static void bind(int unit,int texture){glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,texture);}
    private static byte[] read(int w,int h){var bytes=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,bytes);byte[] result=new byte[bytes.remaining()];bytes.get(result);return result;}
    private static long openContext(){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(128,96,"MCVulkanRT composite test",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();return window;
    }

    @Test void packagedPrintPreservesEveryRgbaByteComparedToSeparateSceneColor(){
        long window=openContext();
        try {
            int program=glCreateProgram();
            for(var stage:ShaderType.values()){
                var path=stage==ShaderType.VERTEX?"core/screenquad":"core/print_resolve";
                var id=Identifier.fromNamespaceAndPath("mcvulkanrt",path);
                glAttachShader(program,PrecompiledDisplayShaders.loadOpenGl(id,stage,ShaderDefines.EMPTY).getShaderId());
            }
            glLinkProgram(program);
            assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
            glUseProgram(program);glBindVertexArray(glGenVertexArrays());
            glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            int ubo=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,ubo);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("AtmosphereFrame"),ubo);
            int w=71,h=39;glViewport(0,0,w,h);
            Random rng=new Random(73201);byte[] original=new byte[w*h*4],bloom=new byte[9*5*4];
            rng.nextBytes(original);rng.nextBytes(bloom);
            var pixels=ByteBuffer.allocateDirect(original.length).put(original).flip();
            int copied=texture(w,h,pixels),target=texture(w,h,pixels),lens=texture(9,5,ByteBuffer.allocateDirect(bloom.length).put(bloom).flip());
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            bind(DisplayShaderLayout.samplerSlot("InSampler"),lens);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
            assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
            for(float daylight:new float[]{0f,.5f,1f}){
                float[] atmosphere=new float[48];atmosphere[45]=daylight; // Finish.y in std140
                glBufferData(GL_UNIFORM_BUFFER,atmosphere,GL_STATIC_DRAW);
                bind(DisplayShaderLayout.samplerSlot("SceneSampler"),copied);glDrawArrays(GL_TRIANGLES,0,3);
                byte[] expected=read(w,h);
                bind(DisplayShaderLayout.samplerSlot("SceneSampler"),target);
                glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
                ShadowPresenter.nativeColorBarrier();glDrawArrays(GL_TRIANGLES,0,3);
                byte[] actual=read(w,h);assertArrayEquals(expected,actual,"daylight="+daylight);
                int changed=0;
                for(int i=0;i<actual.length;i+=4){
                    assertEquals(original[i+3],actual[i+3]);if(original[i]!=actual[i])changed++;
                }
                assertTrue(changed>w*h/2);assertEquals(GL_NO_ERROR,glGetError());
            }
        } finally {GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }

    @Test void samePixelBarrierMatchesCopiedNativeColorForEveryPixel()throws Exception{
        long window=openContext();
        int program=0,vertex=0,fragment=0,vao=0,fbo=0;
        try {
            assertTrue(GL.getCapabilities().OpenGL45||GL.getCapabilities().GL_ARB_texture_barrier);
            vertex=shader(GL_VERTEX_SHADER,"#version 330\nout vec2 texCoord; void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);texCoord=p;gl_Position=vec4(p*2.0-1.0,0,1);}");
            String source;try(var in=getClass().getClassLoader().getResourceAsStream("assets/mcvulkanrt/shaders/core/terrain_shadow.fsh")){assertNotNull(in);source=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            fragment=shader(GL_FRAGMENT_SHADER,WorldShaderFixture.expand(source));program=glCreateProgram();glAttachShader(program,vertex);glAttachShader(program,fragment);glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
            WorldShaderFixture.bindNeutralFog(program);
            glUseProgram(program);glUniform1i(glGetUniformLocation(program,"InSampler"),0);glUniform1i(glGetUniformLocation(program,"DepthSampler"),1);glUniform1i(glGetUniformLocation(program,"NativeSampler"),2);
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_SCISSOR_TEST);glDisable(GL_FRAMEBUFFER_SRGB);glColorMask(true,true,true,false);
            Random random=new Random(20261108);long checked=0,bright=0,dark=0;
            for(int test=0;test<24;test++){int w=31+test*3,h=23+test*2,mw=test%3==0?w:Math.max(1,w/2),mh=test%3==0?h:Math.max(1,h/2);
                byte[] original=new byte[w*h*4];random.nextBytes(original);var nativeBytes=ByteBuffer.allocateDirect(original.length);nativeBytes.put(original).flip();
                var maskBytes=ByteBuffer.allocateDirect(mw*mh*4);for(int i=0;i<mw*mh;i++)maskBytes.put((byte)random.nextInt(256)).put((byte)random.nextInt(256)).put((byte)random.nextInt(256)).put((byte)255);maskBytes.flip();
                int target=texture(w,h,nativeBytes.duplicate()),copy=texture(w,h,nativeBytes.duplicate()),mask=texture(mw,mh,maskBytes),depth=glGenTextures();
                try {glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,depth);var depthBytes=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder()).asFloatBuffer();for(int i=0;i<w*h;i++)depthBytes.put(i%13==0?0f:.001f+random.nextFloat()*.999f);depthBytes.flip();glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,w,h,0,GL_RED,GL_FLOAT,depthBytes);parameters();
                    glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));glViewport(0,0,w,h);bind(0,mask);bind(1,depth);bind(2,copy);glDrawArrays(GL_TRIANGLES,0,3);byte[] expected=read(w,h);
                    glBindTexture(GL_TEXTURE_2D,target);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,nativeBytes.duplicate());bind(2,target);ShadowPresenter.nativeColorBarrier();glDrawArrays(GL_TRIANGLES,0,3);byte[] actual=read(w,h);
                    assertArrayEquals(expected,actual,"All color/alpha bytes must match for scene "+test);assertEquals(GL_NO_ERROR,glGetError());
                    for(int i=0;i<actual.length;i++)if(i%4!=3){int value=Byte.toUnsignedInt(actual[i]),prior=Byte.toUnsignedInt(original[i]);if(value>prior)bright++;if(value<prior)dark++;}checked+=(long)w*h;
                }finally{glDeleteTextures(target);glDeleteTextures(copy);glDeleteTextures(mask);glDeleteTextures(depth);}
            }
            assertTrue(bright>100&&dark>100,"Both >1x brightening and shadow attenuation must be exercised");
            System.out.println("NATIVE_COMPOSITE_BARRIER_COPY_EXACT_PIXELS_OK cases=24 pixels="+checked+" bright="+bright+" dark="+dark);
        }finally{if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);if(program!=0)glDeleteProgram(program);if(vertex!=0)glDeleteShader(vertex);if(fragment!=0)glDeleteShader(fragment);GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }
}
