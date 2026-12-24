package top.ceroxe.mcvulkanrt.bridge;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class CasterRasterStateGpuTest {
    @Test
    void captureIsReadOnlyAndRestoresAfterException() {
        assertTrue(glfwInit(), "GLFW initialization");
        long window = 0;
        try {
            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Caster state isolation", 0, 0);
            assertNotEquals(0L, window, "OpenGL 4.5 context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            verifyGuard();
        } finally {
            if (window != 0) {
                GL.setCapabilities(null);
                glfwMakeContextCurrent(0);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
        }
    }

    private static void verifyGuard() {
        int binding = DisplayShaderLayout.BLOCKS.indexOf("DrySurfaceFrame");
        assertTrue(binding >= 0);
        int program = glCreateShaderProgramv(GL_VERTEX_SHADER, """
                #version 450 core
                out gl_PerVertex { vec4 gl_Position; };
                void main() { gl_Position = vec4(0.0); }
                """);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
        glUseProgram(program);
        glBindVertexArray(glCreateVertexArrays());
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, glCreateFramebuffers());
        glBindFramebuffer(GL_READ_FRAMEBUFFER, glCreateFramebuffers()); // Unrelated sentinel.
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, glCreateBuffers());
        glViewportIndexedf(0, 1.25f, 2.5f, 21, 17);
        glScissorIndexed(0, 3, 4, 11, 13);
        glEnablei(GL_SCISSOR_TEST, 0);
        glViewportIndexedf(1, 4, 5, 6, 7);
        glScissorIndexed(1, 1, 2, 8, 9);
        glEnablei(GL_SCISSOR_TEST, 1);
        glDepthRangeIndexed(1, .125, .75);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_GEQUAL);
        glDepthMask(false);
        glDepthRangeIndexed(0, .875, .25);
        glDisable(GL_CULL_FACE);
        glEnable(GL_POLYGON_OFFSET_FILL);
        glDisable(GL_RASTERIZER_DISCARD);
        glClipControl(GL_UPPER_LEFT, GL_ZERO_TO_ONE);
        glColorMaski(0, true, false, false, true);
        glEnablei(GL_BLEND, 0);
        glBlendEquationSeparatei(0, GL_FUNC_REVERSE_SUBTRACT, GL_FUNC_SUBTRACT);
        glBlendFuncSeparatei(0, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_DST_ALPHA, GL_ONE_MINUS_DST_ALPHA);
        glColorMaski(1, false, true, true, false);
        glDisablei(GL_BLEND, 1);
        glBlendEquationSeparatei(1, GL_MIN, GL_MAX);
        glBlendFuncSeparatei(1, GL_ONE, GL_DST_COLOR, GL_ONE_MINUS_SRC_ALPHA, GL_SRC_ALPHA);

        int texture6 = glCreateTextures(GL_TEXTURE_2D), texture7 = glCreateTextures(GL_TEXTURE_2D);
        int otherTarget0 = glCreateTextures(GL_TEXTURE_3D);
        int sampler0 = glCreateSamplers(), sampler6 = glCreateSamplers(), sampler7 = glCreateSamplers();
        glBindTextureUnit(0, otherTarget0); // 2D remains unbound; restoring it must not clear the 3D target.
        glBindTextureUnit(6, texture6);
        glBindTextureUnit(7, texture7);
        glBindSampler(0, sampler0);
        glBindSampler(6, sampler6);
        glBindSampler(7, sampler7);
        glActiveTexture(GL_TEXTURE0 + 3);

        long alignment = glGetInteger(GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT);
        int rangeBuffer = glCreateBuffers(), genericBuffer = glCreateBuffers();
        glNamedBufferData(rangeBuffer, 2 * alignment + 512, GL_STATIC_DRAW);
        glNamedBufferData(genericBuffer, 512L, GL_STATIC_DRAW);
        glBindBufferRange(GL_UNIFORM_BUFFER, binding, rangeBuffer, alignment, 112);
        glBindBuffer(GL_UNIFORM_BUFFER, genericBuffer);

        var before = snapshot(binding);
        assertEquals(List.of(rangeBuffer, alignment, 112L, genericBuffer), before.get("UBO"));
        assertEquals(List.of(0, otherTarget0, texture6, texture7, sampler0, sampler6, sampler7, GL_TEXTURE0 + 3), before.get("textures and samplers"));
        assertEquals(List.of(true, GL_FUNC_REVERSE_SUBTRACT, GL_FUNC_SUBTRACT,
                GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_DST_ALPHA, GL_ONE_MINUS_DST_ALPHA), before.get("blend 0"));
        assertEquals(List.of(false, GL_MIN, GL_MAX, GL_ONE, GL_DST_COLOR, GL_ONE_MINUS_SRC_ALPHA, GL_SRC_ALPHA), before.get("blend 1"));
        assertEquals(List.of(true, false, false, true), before.get("color mask 0"));
        assertEquals(List.of(false, true, true, false), before.get("color mask 1"));
        assertEquals(GL_NO_ERROR, glGetError(), "baseline setup and state queries");

        var sentinel = new IllegalStateException("deliberate caster failure");
        var thrown = assertThrows(IllegalStateException.class, () -> {
            try (var ignored = new CasterRasterState()) {
                assertStateEquals(before, snapshot(binding), "capture alone");
                assertEquals(GL_NO_ERROR, glGetError(), "capture");

                glUseProgram(0);
                glBindVertexArray(0);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
                glBindBuffer(GL_DRAW_INDIRECT_BUFFER, 0);
                glViewportIndexedf(0, 0, 0, 7, 8);
                glScissorIndexed(0, 0, 0, 5, 6);
                glDisablei(GL_SCISSOR_TEST, 0);
                glDisable(GL_DEPTH_TEST);
                glDepthFunc(GL_LESS);
                glDepthMask(true);
                glDepthRangeIndexed(0, 0, 1);
                glEnable(GL_CULL_FACE);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glEnable(GL_RASTERIZER_DISCARD);
                glClipControl(GL_LOWER_LEFT, GL_NEGATIVE_ONE_TO_ONE);
                glColorMaski(0, false, true, true, false);
                glDisablei(GL_BLEND, 0);
                glBlendEquationi(0, GL_FUNC_ADD);
                glBlendFunci(0, GL_ZERO, GL_SRC_COLOR);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, texture6);
                glBindSampler(0, 0);
                glActiveTexture(GL_TEXTURE0 + 6);
                glBindTexture(GL_TEXTURE_2D, 0);
                glBindSampler(6, 0);
                glActiveTexture(GL_TEXTURE0 + 7);
                glBindTexture(GL_TEXTURE_2D, texture6);
                glBindSampler(7, sampler6);
                glBindBufferRange(GL_UNIFORM_BUFFER, binding, genericBuffer, 0, 64);
                glBindBuffer(GL_UNIFORM_BUFFER, rangeBuffer);
                assertEquals(GL_NO_ERROR, glGetError(), "state mutation");
                throw sentinel;
            }
        });
        assertSame(sentinel, thrown);
        assertEquals(0, thrown.getSuppressed().length, "restoration must not throw");
        assertStateEquals(before, snapshot(binding), "exceptional close");
        assertEquals(GL_NO_ERROR, glGetError(), "restoration and state queries");
    }

    private static void assertStateEquals(Map<String, Object> expected, Map<String, Object> actual, String phase) {
        expected.forEach((name, value) -> assertEquals(value, actual.get(name), phase + ": " + name));
    }

    private static Map<String, Object> snapshot(int binding) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("program", glGetInteger(GL_CURRENT_PROGRAM));
        state.put("VAO", glGetInteger(GL_VERTEX_ARRAY_BINDING));
        state.put("draw framebuffer", glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
        state.put("read framebuffer", glGetInteger(GL_READ_FRAMEBUFFER_BINDING));
        state.put("draw indirect buffer", glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING));
        for (int i = 0; i < 2; i++) {
            float[] view = new float[4];
            int[] scissor = new int[4];
            double[] range = new double[2];
            glGetFloati_v(GL_VIEWPORT, i, view);
            glGetIntegeri_v(GL_SCISSOR_BOX, i, scissor);
            glGetDoublei_v(GL_DEPTH_RANGE, i, range);
            state.put("viewport " + i, List.of(view[0], view[1], view[2], view[3]));
            state.put("scissor " + i, List.of(glIsEnabledi(GL_SCISSOR_TEST, i), scissor[0], scissor[1], scissor[2], scissor[3]));
            state.put("depth range " + i, List.of(range[0], range[1]));
        }
        state.put("depth", List.of(glIsEnabled(GL_DEPTH_TEST), glGetInteger(GL_DEPTH_FUNC), glGetBoolean(GL_DEPTH_WRITEMASK)));
        state.put("cull face", glIsEnabled(GL_CULL_FACE));
        state.put("polygon offset fill", glIsEnabled(GL_POLYGON_OFFSET_FILL));
        state.put("rasterizer discard", glIsEnabled(GL_RASTERIZER_DISCARD));
        state.put("clip control", List.of(glGetInteger(GL_CLIP_ORIGIN), glGetInteger(GL_CLIP_DEPTH_MODE)));
        try (var stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            for (int i = 0; i < 2; i++) {
                glGetBooleani_v(GL_COLOR_WRITEMASK, i, mask);
                state.put("color mask " + i, List.of(mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0));
                state.put("blend " + i, List.of(glIsEnabledi(GL_BLEND, i),
                        glGetIntegeri(GL_BLEND_EQUATION_RGB, i), glGetIntegeri(GL_BLEND_EQUATION_ALPHA, i),
                        glGetIntegeri(GL_BLEND_SRC_RGB, i), glGetIntegeri(GL_BLEND_DST_RGB, i),
                        glGetIntegeri(GL_BLEND_SRC_ALPHA, i), glGetIntegeri(GL_BLEND_DST_ALPHA, i)));
            }
        }

        // Read through the active unit selector rather than the guard's indexed texture queries.
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int twoD0 = glGetInteger(GL_TEXTURE_BINDING_2D), threeD0 = glGetInteger(GL_TEXTURE_BINDING_3D);
        glActiveTexture(GL_TEXTURE0 + 6);
        int twoD6 = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(GL_TEXTURE0 + 7);
        int twoD7 = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(active);
        state.put("textures and samplers", List.of(twoD0, threeD0, twoD6, twoD7,
                glGetIntegeri(GL_SAMPLER_BINDING, 0), glGetIntegeri(GL_SAMPLER_BINDING, 6), glGetIntegeri(GL_SAMPLER_BINDING, 7), active));
        state.put("UBO", List.of(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, binding),
                glGetInteger64i(GL_UNIFORM_BUFFER_START, binding), glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, binding),
                glGetInteger(GL_UNIFORM_BUFFER_BINDING)));
        return state;
    }
}
