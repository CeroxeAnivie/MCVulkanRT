package top.ceroxe.mcvulkanrt.shaders;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.Uniform;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.ARBGLSPIRV.*;
import static org.lwjgl.opengl.GL20C.*;
import static org.lwjgl.opengl.GL31C.*;
import static org.lwjgl.opengl.GL41C.glShaderBinary;
import static org.lwjgl.opengl.GL43C.GL_COMPUTE_SHADER;

/** Loads build-time SPIR-V for mod-owned render pipelines. */
public final class PrecompiledDisplayShaders {
    private PrecompiledDisplayShaders() { }

    public static boolean owns(Identifier id) {
        return id.getNamespace().equals(DisplayShaderLayout.NAMESPACE);
    }

    public static void setupOpenGlBindings(GlProgram program,List<BindGroupLayout> layouts) {
        BindGroupLayout.ensureCompatible(layouts);
        var uniforms=program.getUniforms();
        int samplerBindings=0;
        for(String name:BindGroupLayout.flattenSamplers(layouts)) {
            int binding=DisplayShaderLayout.samplerSlot(name);
            if(binding<0||(samplerBindings&(1<<binding))!=0)throw new IllegalArgumentException("Invalid packaged sampler binding: "+name);
            samplerBindings|=1<<binding;
            // SPIR-V sets the sampler value at link. A -1 location tells GL
            // not to overwrite it; Blaze3D still binds the texture at its slot.
            uniforms.put(name,new Uniform.Sampler(-1,binding));
        }
        int programId=program.getProgramId();
        int activeBlocks=0;
        for(int index=0,count=glGetProgrami(programId,GL_ACTIVE_UNIFORM_BLOCKS);index<count;++index){
            int binding=glGetActiveUniformBlocki(programId,index,GL_UNIFORM_BLOCK_BINDING);
            if(binding>=DisplayShaderLayout.BLOCKS.size())throw new IllegalArgumentException("Unknown packaged UBO binding: "+binding);
            activeBlocks|=1<<binding;
        }
        for(var uniform:BindGroupLayout.flattenUniforms(layouts)) {
            if(uniform.type()!=UniformType.UNIFORM_BUFFER)throw new IllegalArgumentException("Unsupported packaged uniform: "+uniform.name());
            int slot=slot(DisplayShaderLayout.BLOCKS,uniform.name());
            if((activeBlocks&(1<<slot))!=0)uniforms.put(uniform.name(),new Uniform.Ubo(slot));
            activeBlocks&=~(1<<slot);
        }
        // Vanilla automatically supplies these global blocks when the layout
        // does not declare them explicitly. Keep the same contract by slot.
        while(activeBlocks!=0) {
            int slot=Integer.numberOfTrailingZeros(activeBlocks);
            String name=DisplayShaderLayout.BLOCKS.get(slot);
            if(!GlProgram.BUILT_IN_UNIFORMS.contains(name))throw new IllegalArgumentException("Missing packaged UBO layout: "+name);
            uniforms.put(name,new Uniform.Ubo(slot));
            activeBlocks&=~(1<<slot);
        }
    }

    private static int slot(List<String> slots,String name) {
        int index=slots.indexOf(name);
        if(index<0)throw new IllegalArgumentException("Unknown packaged shader input: "+name);
        return index;
    }

    public static GlShaderModule loadOpenGl(Identifier id, ShaderType type, ShaderDefines defines) {
        var capabilities = GL.getCapabilities();
        if (!capabilities.OpenGL46 && !capabilities.GL_ARB_gl_spirv) {
            throw new UnsupportedOperationException("Packaged Minecraft render shaders require OpenGL SPIR-V support");
        }
        String stage = type == ShaderType.VERTEX ? "vsh" : "fsh";
        String name = id.getPath().substring("core/".length());
        byte[] bytes = read(DisplayShaderLayout.resource("gl", name, stage, defines.values(), defines.flags()));
        int shader = glCreateShader(type == ShaderType.VERTEX ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
        try {
            ByteBuffer binary = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
            try {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    glShaderBinary(stack.ints(shader), GL_SHADER_BINARY_FORMAT_SPIR_V_ARB, binary);
                }
                specialize(shader, capabilities.OpenGL46);
            } finally {
                MemoryUtil.memFree(binary);
            }
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) {
                throw new IllegalStateException("GPU rejected packaged shader " + id + ": " + glGetShaderInfoLog(shader));
            }
            return new GlShaderModule(shader, id, type);
        } catch (RuntimeException | Error failure) {
            glDeleteShader(shader);
            throw failure;
        }
    }

    public static ByteBuffer loadVulkan(Identifier id, ShaderType type, ShaderDefines defines) {
        String stage = type == ShaderType.VERTEX ? "vsh" : "fsh";
        String name = id.getPath().substring("core/".length());
        byte[] bytes = read(DisplayShaderLayout.resource("vk", name, stage, defines.values(), defines.flags()));
        return MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
    }

    public static com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule vulkanModule(Identifier id, ShaderType type, ShaderDefines defines) {
        var binary = loadVulkan(id,type,defines);
        try {
            // Blaze3D retains and patches this exact buffer; ownership ends at module.close().
            return com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule.createFromSpirv(id.toDebugFileName(),binary);
        } catch (com.mojang.blaze3d.vulkan.glsl.ShaderCompileException e) {
            MemoryUtil.memFree(binary);
            throw new IllegalStateException("Invalid packaged Vulkan shader " + id,e);
        } catch (RuntimeException | Error e) {
            MemoryUtil.memFree(binary);
            throw e;
        }
    }

    public static byte[] compute(String name) {
        return read(DisplayShaderLayout.resource("gl", name, "comp", java.util.Map.of(), java.util.Set.of()));
    }

    public static int loadComputeProgram(String name) {
        var capabilities = GL.getCapabilities();
        if (!capabilities.OpenGL46 && !capabilities.GL_ARB_gl_spirv) {
            throw new UnsupportedOperationException("Packaged compute shaders require OpenGL SPIR-V support");
        }
        byte[] bytes = compute(name);
        ByteBuffer binary = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        int program = 0;
        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                glShaderBinary(stack.ints(shader), GL_SHADER_BINARY_FORMAT_SPIR_V_ARB, binary);
            }
            specialize(shader, capabilities.OpenGL46);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) {
                throw new IllegalStateException("GPU rejected packaged compute shader: " + name + ": " + glGetShaderInfoLog(shader));
            }
            program = glCreateProgram();
            glAttachShader(program, shader);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == 0) {
                throw new IllegalStateException("GPU could not link packaged compute shader " + name + ": " + glGetProgramInfoLog(program));
            }
            return program;
        } catch (RuntimeException | Error failure) {
            if (program != 0) glDeleteProgram(program);
            throw failure;
        } finally {
            MemoryUtil.memFree(binary);
            glDeleteShader(shader);
        }
    }

    private static void specialize(int shader, boolean core) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var noConstants = stack.mallocInt(0);
            if (core) org.lwjgl.opengl.GL46C.glSpecializeShader(shader, "main", noConstants, noConstants);
            else glSpecializeShaderARB(shader, "main", noConstants, noConstants);
        }
    }

    private static byte[] read(String resource) {
        String path = "/" + resource;
        try (var input = PrecompiledDisplayShaders.class.getResourceAsStream(path)) {
            if (input == null) throw new IOException("Missing packaged SPIR-V: " + path);
            byte[] bytes = input.readAllBytes();
            if (bytes.length < Integer.BYTES || (bytes.length & 3) != 0
                    || ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt() != 0x07230203) {
                throw new IOException("Invalid packaged SPIR-V: " + path);
            }
            return bytes;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot load packaged display shader", error);
        }
    }
}
