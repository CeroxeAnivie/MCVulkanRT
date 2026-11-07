package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.shaders.ShaderType;
import java.io.IOException;
import java.nio.ByteBuffer;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.opengl.GL20C.*;
import static org.lwjgl.opengl.GL41C.glShaderBinary;
import static org.lwjgl.opengl.ARBGLSPIRV.*;

/** Loads build-time SPIR-V; source compilation has no fallback in this path. */
public final class PrecompiledComposite {
    private PrecompiledComposite() { }
    public static int samplerLocation(String name) {
        return switch(name) {case "InSampler"->0;case "NativeSampler"->1;case "DepthSampler"->2;
            default->throw new IllegalArgumentException("Unknown precompiled composite sampler: "+name);};
    }
    public static GlShaderModule load(Identifier id,ShaderType type) {
        var caps=GL.getCapabilities();
        if(!caps.OpenGL46&&!caps.GL_ARB_gl_spirv)
            throw new UnsupportedOperationException("Precompiled lighting composite requires OpenGL SPIR-V support");
        boolean vertex=id.getPath().equals("core/direct_lighting_vertex")&&type==ShaderType.VERTEX;
        boolean fragment=id.getPath().equals("core/direct_lighting")&&type==ShaderType.FRAGMENT;
        if(!vertex&&!fragment)throw new IllegalArgumentException("Unknown precompiled lighting shader: "+id+" "+type);
        String resource="/assets/mcvulkanrt/shaders/precompiled/"+(vertex?"direct_lighting_vertex":"direct_lighting")+".spv";
        byte[] bytes;
        try(var input=PrecompiledComposite.class.getResourceAsStream(resource)) {
            if(input==null)throw new IOException("Missing build-time shader: "+resource);
            bytes=input.readAllBytes();
        } catch(IOException error) {throw new IllegalStateException("Cannot load precompiled lighting shader",error);}
        ByteBuffer binary=MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
        int shader=glCreateShader(vertex?GL_VERTEX_SHADER:GL_FRAGMENT_SHADER);
        try {
            glShaderBinary(new int[]{shader},GL_SHADER_BINARY_FORMAT_SPIR_V_ARB,binary);
            if(caps.OpenGL46)org.lwjgl.opengl.GL46C.glSpecializeShader(shader,"main",new int[0],new int[0]);
            else glSpecializeShaderARB(shader,"main",new int[0],new int[0]);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==0)
                throw new IllegalStateException("GPU rejected precompiled lighting shader: "+glGetShaderInfoLog(shader));
            System.out.println("MC_PRECOMPILED_COMPOSITE_LOADED shader="+id+" bytes="+bytes.length+" sourceCompiler=false");
            return new GlShaderModule(shader,id,type);
        } catch(RuntimeException|Error failure) {glDeleteShader(shader);throw failure;}
        finally {MemoryUtil.memFree(binary);}
    }
}
