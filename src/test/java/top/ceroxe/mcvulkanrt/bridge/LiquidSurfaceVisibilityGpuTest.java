package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.ShaderType;
import java.nio.FloatBuffer;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class LiquidSurfaceVisibilityGpuTest {
    private static final int SIZE = 32;
    private static final int DRY_COLOR = 0xff000000;

    @Test void nearestSurfaceWinsAndNativeDepthRoundoffDoesNotBreakCoverage() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        long context = GLFW.glfwCreateWindow(SIZE, SIZE, "Liquid surface visibility test", 0, 0);
        try {
            assertNotEquals(0, context);
            GLFW.glfwMakeContextCurrent(context);
            GL.createCapabilities();
            checkSurfacePass();
        } finally {
            GL.setCapabilities(null);
            GLFW.glfwMakeContextCurrent(0);
            if (context != 0) GLFW.glfwDestroyWindow(context);
            GLFW.glfwTerminate();
        }
    }

    private static void checkSurfacePass() {
        // Both quads cover the viewport and the first is nearer at every pixel in reverse Z.
        int vertices = glCreateBuffers();
        glNamedBufferData(vertices, new float[]{
                -1,-1,.50f, 1,-1,.75f, 1,1,.75f, 1,1,.75f, -1,1,.50f, -1,-1,.50f,
                -1,-1,.15f, 1,-1,.15f, 1,1,.40f, 1,1,.40f, -1,1,.40f, -1,-1,.15f
        }, GL_STATIC_DRAW);
        int vao = glCreateVertexArrays();
        glVertexArrayVertexBuffer(vao, 0, vertices, 0, 3 * Float.BYTES);
        glEnableVertexArrayAttrib(vao, 0);
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glEnableVertexArrayAttrib(vao, 6);
        glVertexArrayAttribFormat(vao, 6, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 6, 0);
        glBindVertexArray(vao);
        glVertexAttribI1ui(4, 0);
        glVertexAttrib4f(5, 1.333f, 0, .09f, 0);

        float[] frame = new float[64];
        identity(frame, 0);
        identity(frame, 16);
        frame[34] = -1; // EyeOffset.z
        frame[45] = 1; // Control.y: extinction scale
        uniform("LiquidFrame", frame);
        float[] section = new float[40];
        identity(section, 0);
        identity(section, 20); // TerrainView
        uniform("LiquidSection", section);
        uniform("Globals", new float[12]);
        float[] projection = new float[16];
        identity(projection, 0);
        uniform("Projection", projection);

        int visibility = texture(GL_DEPTH_COMPONENT32F);
        int particleDepth = texture(GL_DEPTH_COMPONENT32F);
        int sceneDepth = texture(GL_DEPTH_COMPONENT32F);
        int output = texture(GL_RGBA8);
        int nativeColor = texture(GL_RGBA8);
        int sceneColor = texture(GL_RGBA8);
        int opticalDepth = texture(GL_RGBA8);
        glClearTexImage(sceneColor, 0, GL_RGBA, GL_FLOAT, new float[]{.36f, .58f, .77f, 1});
        glClearTexImage(opticalDepth, 0, GL_RGBA, GL_FLOAT, new float[]{0, 0, 0, 0});
        int depth = texture(GL_DEPTH_COMPONENT32F);
        int fbo = glCreateFramebuffers();
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, output, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckNamedFramebufferStatus(fbo, GL_FRAMEBUFFER));
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, SIZE, SIZE);
        glClipControl(GL_LOWER_LEFT, GL_ZERO_TO_ONE);
        glEnable(GL_DEPTH_TEST);
        var pipeline = LiquidMedia.SURFACE;
        var depthState = pipeline.getDepthStencilState();
        assertEquals(CompareOp.GREATER_THAN_OR_EQUAL, depthState.depthTest());
        glDepthFunc(GL_GEQUAL);
        glDepthMask(depthState.writeDepth());
        bind("LiquidVisibilitySampler", visibility);
        bind("ParticleDepthSampler", particleDepth);
        bind("DepthSampler", sceneDepth);
        bind("SceneSampler", sceneColor);
        bind("NativeSampler", nativeColor);
        bind("OpticalDepthSampler", opticalDepth);

        int program = glCreateProgram();
        try {
            // The isolated context owns these modules; no Minecraft render thread is started.
            var defines = pipeline.getShaderDefines();
            var vertex = PrecompiledDisplayShaders.loadOpenGl(pipeline.getVertexShader(), ShaderType.VERTEX, defines);
            var fragment = PrecompiledDisplayShaders.loadOpenGl(pipeline.getFragmentShader(), ShaderType.FRAGMENT, defines);
            glAttachShader(program, vertex.getShaderId());
            glAttachShader(program, fragment.getShaderId());
            glLinkProgram(program);
            assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
            glUseProgram(program);

            float[] nativeDepth = new float[SIZE * SIZE];
            writeDepth(visibility, nativeDepth);
            writeDepth(particleDepth, new float[SIZE * SIZE]);
            writeDepth(sceneDepth, nativeDepth);
            int[] near = draw(0);
            nativeDepth = readDepth();
            assertTrue(Arrays.stream(near).noneMatch(pixel -> pixel == DRY_COLOR));
            assertTrue(Arrays.stream(draw(6)).noneMatch(pixel -> pixel == DRY_COLOR));
            float[] farDepth = readDepth();
            for (int i = 0; i < nativeDepth.length; i++) {
                assertTrue(nativeDepth[i] > farDepth[i], "Invalid near/far fixture depth at pixel " + i);
            }
            assertArrayEquals(near, draw(0, 6));
            assertArrayEquals(nativeDepth, readDepth());
            assertArrayEquals(near, draw(6, 0));
            assertArrayEquals(nativeDepth, readDepth());

            // A nearer translucent particle depth preserves the native particle pixel
            // instead of allowing the later liquid composite to overwrite it.
            float[] foregroundParticle = new float[SIZE * SIZE];
            Arrays.fill(foregroundParticle, .90f);
            writeDepth(particleDepth, foregroundParticle);
            assertTrue(Arrays.stream(draw(0)).allMatch(pixel -> pixel == DRY_COLOR));
            Arrays.fill(foregroundParticle, .10f);
            writeDepth(particleDepth, foregroundParticle);
            assertTrue(Arrays.stream(draw(0)).noneMatch(pixel -> pixel == DRY_COLOR));
            writeDepth(sceneDepth, nativeDepth);
            writeDepth(particleDepth, nativeDepth);
            assertArrayEquals(near,draw(0),"Identical pre- and post-particle depth does not identify a foreground particle");
            writeDepth(particleDepth, new float[SIZE * SIZE]);

            int[] expected = near.clone();
            for (int i = 0; i < expected.length; i++) {
                if (i % SIZE >= SIZE / 2) expected[i] = DRY_COLOR;
            }
            // The native pass can land on either side of our rasterized depth.
            // A genuine foreground occluder on the right must still win.
            for (int offset : new int[]{-4, 0, 4}) {
                float[] occlusion = nativeDepth.clone();
                for (int i = 0; i < occlusion.length; i++) {
                    occlusion[i] = i % SIZE < SIZE / 2
                            ? Float.intBitsToFloat(Float.floatToRawIntBits(occlusion[i]) + offset)
                            : occlusion[i] + .01f;
                }
                writeDepth(visibility, occlusion);
                assertArrayEquals(expected, draw(0, 6), "Native depth offset: " + offset + " ULPs");
            }

            // Lava still shades from the current animated native color, not a cached previous surface.
            glVertexAttrib4f(5, 1.45f, 1, .75f, .25f);
            glClearTexImage(nativeColor, 0, GL_RGBA, GL_FLOAT, new float[]{.26f,.10f,.03f,1});
            int dark = draw(0)[0];
            glClearTexImage(nativeColor, 0, GL_RGBA, GL_FLOAT, new float[]{.94f,.62f,.12f,1});
            assertNotEquals(dark, draw(0)[0]);
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            glDeleteProgram(program);
            // The isolated context owns the remaining textures, buffers and framebuffer.
        }
    }

    private static int[] draw(int... firstVertices) {
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, 1});
        glClearBufferfv(GL_DEPTH, 0, new float[]{0});
        for (int first : firstVertices) glDrawArrays(GL_TRIANGLES, first, 6);
        int[] pixels = new int[SIZE * SIZE];
        glReadPixels(0, 0, SIZE, SIZE, GL_RGBA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
        return pixels;
    }

    private static float[] readDepth() {
        float[] pixels = new float[SIZE * SIZE];
        glReadPixels(0, 0, SIZE, SIZE, GL_DEPTH_COMPONENT, GL_FLOAT, pixels);
        return pixels;
    }

    private static void identity(float[] block, int offset) {
        for (int i = 0; i < 4; i++) block[offset + 5 * i] = 1;
    }

    private static int uniform(String block, float[] values) {
        int buffer = glCreateBuffers();
        glNamedBufferData(buffer, values, GL_STATIC_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER, DisplayShaderLayout.BLOCKS.indexOf(block), buffer);
        return buffer;
    }

    private static int texture(int format) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, SIZE, SIZE);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        return texture;
    }

    private static void bind(String sampler, int texture) {
        glBindTextureUnit(DisplayShaderLayout.samplerSlot(sampler), texture);
    }

    private static void writeDepth(int texture, float[] values) {
        FloatBuffer data = MemoryUtil.memAllocFloat(values.length);
        try {
            data.put(values).flip();
            glTextureSubImage2D(texture, 0, 0, 0, SIZE, SIZE, GL_DEPTH_COMPONENT, GL_FLOAT, data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }
}
