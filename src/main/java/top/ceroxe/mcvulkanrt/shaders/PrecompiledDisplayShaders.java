package top.ceroxe.mcvulkanrt.shaders;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.shaders.ShaderType;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.ARBGLSPIRV.*;
import static org.lwjgl.opengl.GL20C.*;
import static org.lwjgl.opengl.GL41C.glShaderBinary;
import static org.lwjgl.opengl.GL43C.GL_COMPUTE_SHADER;

/** Loads build-time SPIR-V for mod-owned render pipelines. */
public final class PrecompiledDisplayShaders {
    private PrecompiledDisplayShaders() { }

    public static boolean owns(Identifier id) {
        return id.getNamespace().equals(DisplayShaderLayout.NAMESPACE);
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
