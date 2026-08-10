package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/**
 * Real host OpenGL replay smoke for a position-only IR triangle.
 *
 * <p>This intentionally lives in tests: Minecraft production remains Vulkan-only. It proves the
 * replay backend can consume an immutable IR and produce pixels; the Minecraft-vs-replay image
 * comparison remains a separate gate until a vanilla frame capture is connected.
 */
public final class RtOpenGlReplaySelfTest {
    private static final int WIDTH = 64;
    private static final int HEIGHT = 64;

    private RtOpenGlReplaySelfTest() {
    }

    public static void main(String[] args) {
        RtRenderIr ir = testFrame();
        if (!GLFW.glfwInit()) {
            throw new AssertionError("GLFW initialization failed; OpenGL replay is BLOCKED");
        }
        long window = 0L;
        int program = 0;
        int vao = 0;
        int vbo = 0;
        int framebuffer = 0;
        int texture = 0;
        try {
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "MCVulkanRT capture oracle", 0L, 0L);
            if (window == 0L) throw new AssertionError("hidden OpenGL window creation failed");
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            program = program();
            vao = GL30.glGenVertexArrays();
            vbo = GL15.glGenBuffers();
            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            ByteBuffer bytes = ir.sections().get(0).vertexBytes();
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, bytes, GL15.GL_STATIC_DRAW);
            GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 12, 0L);
            GL20.glEnableVertexAttribArray(0);

            texture = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, WIDTH, HEIGHT, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            framebuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, texture, 0);
            if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new AssertionError("OpenGL replay framebuffer is incomplete");
            }

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL11.glViewport(0, 0, WIDTH, HEIGHT);
            GL11.glClearColor(0.0F, 0.0F, 0.0F, 1.0F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
            GL11.glFinish();
            ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            GL11.glReadPixels(0, 0, WIDTH, HEIGHT, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            int nonZeroPixels = countNonBlack(pixels);
            if (nonZeroPixels == 0) throw new AssertionError("OpenGL replay produced a blank target");
            long fingerprint = fingerprint(pixels);
            System.out.printf("OPENGL_REPLAY_HOST_PASS pixels=%d fingerprint=0x%x%n",
                    nonZeroPixels, fingerprint);
        } finally {
            if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
            if (texture != 0) GL11.glDeleteTextures(texture);
            if (vbo != 0) GL15.glDeleteBuffers(vbo);
            if (vao != 0) GL30.glDeleteVertexArrays(vao);
            if (program != 0) GL20.glDeleteProgram(program);
            if (window != 0L) GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static RtRenderIr testFrame() {
        ByteBuffer vertices = BufferUtils.createByteBuffer(36);
        FloatBuffer floats = vertices.asFloatBuffer();
        floats.put(new float[]{-0.75F, -0.75F, 0.0F, 0.75F, -0.75F, 0.0F, 0.0F, 0.75F, 0.0F});
        vertices.limit(36).position(0);
        RtRenderIrSection section = RtTerrainCapture.captureSection(
                1L, 1L, 0, 1L,
                new RtVertexLayout(12, 0, -1, -1, -1, -1),
                3, 0, 0,
                new RtMaterialBinding(1L, 1L, 0, 0.0F),
                RtRasterSemantic.OPAQUE,
                RtRenderIrTransform.identity(),
                vertices, ByteBuffer.allocate(0)
        );
        return new RtRenderIr(1L, 1L,
                new RtRenderIrCamera(new float[]{
                        1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1
                }, 0, 0, 0), List.of(section));
    }

    private static int program() {
        int vertex = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        GL20.glShaderSource(vertex, "#version 330 core\nlayout(location=0) in vec3 p;"
                + "void main(){gl_Position=vec4(p,1.0);}\n");
        GL20.glCompileShader(vertex);
        checkShader(vertex, "vertex");
        int fragment = GL20.glCreateShader(GL20.GL_FRAGMENT_SHADER);
        GL20.glShaderSource(fragment, "#version 330 core\nout vec4 c;"
                + "void main(){c=vec4(0.25,0.75,1.0,1.0);}\n");
        GL20.glCompileShader(fragment);
        checkShader(fragment, "fragment");
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vertex);
        GL20.glAttachShader(program, fragment);
        GL20.glLinkProgram(program);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteShader(vertex);
            GL20.glDeleteShader(fragment);
            throw new AssertionError("OpenGL replay program link failed: " + log);
        }
        GL20.glDeleteShader(vertex);
        GL20.glDeleteShader(fragment);
        return program;
    }

    private static void checkShader(int shader, String label) {
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new AssertionError("OpenGL replay " + label + " shader failed: " + log);
        }
    }

    private static int countNonBlack(ByteBuffer pixels) {
        int count = 0;
        for (int i = 0; i < pixels.limit(); i += 4) {
            if ((pixels.get(i) & 0xff) != 0 || (pixels.get(i + 1) & 0xff) != 0
                    || (pixels.get(i + 2) & 0xff) != 0) count++;
        }
        return count;
    }

    private static long fingerprint(ByteBuffer pixels) {
        long hash = 0xCBF2_9CE4_8422_2325L;
        for (int i = 0; i < pixels.limit(); i++) {
            hash ^= Byte.toUnsignedInt(pixels.get(i));
            hash *= 0x1000_0000_01B3L;
        }
        return hash;
    }
}
