package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import static org.lwjgl.opengl.GL45C.*;

/** Independent hidden GL mix oracle, including actual RGBA8 GPU conversion. */
final class NativeSpriteMixGpuOracle implements AutoCloseable {
    private final long window;
    private final GLCapabilities capabilities;
    private final int program;
    NativeSpriteMixGpuOracle() {
        if(!GLFW.glfwInit())throw new IllegalStateException("GLFW initialization failed");
        GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        window=GLFW.glfwCreateWindow(32,32,"Hidden sprite mix oracle",0,0);
        if(window==0)throw new IllegalStateException("Hidden mix context unavailable");
        GLFW.glfwMakeContextCurrent(window);capabilities=GL.createCapabilities();
        int shader=glCreateShader(GL_COMPUTE_SHADER);
        glShaderSource(shader,"""
            #version 450
            layout(local_size_x=1,local_size_y=1) in;
            layout(binding=0) uniform sampler2D currentFrame;
            layout(binding=1) uniform sampler2D nextFrame;
            layout(rgba8,binding=0) writeonly uniform image2D result;
            uniform float progress;
            void main(){ivec2 p=ivec2(gl_GlobalInvocationID.xy);
                imageStore(result,p,mix(texelFetch(currentFrame,p,0),texelFetch(nextFrame,p,0),progress));}
            """);
        glCompileShader(shader);if(glGetShaderi(shader,GL_COMPILE_STATUS)!=GL_TRUE)throw new AssertionError(glGetShaderInfoLog(shader));
        program=glCreateProgram();glAttachShader(program,shader);glLinkProgram(program);glDeleteShader(shader);
        if(glGetProgrami(program,GL_LINK_STATUS)!=GL_TRUE)throw new AssertionError(glGetProgramInfoLog(program));
    }
    private void current(){GLFW.glfwMakeContextCurrent(window);GL.setCapabilities(capabilities);}
    private static int texture(int size,byte[] pixels) {
        int texture=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(texture,1,GL_RGBA8,size,size);
        if(pixels!=null){var data=ByteBuffer.allocateDirect(pixels.length).put(pixels).flip();glTextureSubImage2D(texture,0,0,0,size,size,GL_RGBA,GL_UNSIGNED_BYTE,data);}
        return texture;
    }
    byte[] render(byte[] current,byte[] next,int size,int nativeProgress) {
        if(current.length!=size*size*4||next.length!=current.length||nativeProgress<0||nativeProgress>1000)throw new IllegalArgumentException("Invalid sprite mix fixture");
        current();int a=texture(size,current),b=texture(size,next),output=texture(size,null);
        try {
            glUseProgram(program);glUniform1f(glGetUniformLocation(program,"progress"),nativeProgress/1000f);
            glBindTextureUnit(0,a);glBindTextureUnit(1,b);glBindImageTexture(0,output,0,false,0,GL_WRITE_ONLY,GL_RGBA8);
            glDispatchCompute(size,size,1);glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
            var pixels=ByteBuffer.allocateDirect(current.length);glGetTextureImage(output,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
            if(glGetError()!=GL_NO_ERROR)throw new AssertionError("GL sprite mix failed");
            byte[] result=new byte[current.length];pixels.get(result);return result;
        } finally {glDeleteTextures(a);glDeleteTextures(b);glDeleteTextures(output);}
    }
    @Override public void close(){current();glDeleteProgram(program);GLFW.glfwMakeContextCurrent(0);GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);}
}
