package top.ceroxe.mcvulkanrt.bridge;

import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;

import static org.lwjgl.opengl.GL45C.*;

/** Scopes direct GL state changes to viewport zero, draw buffer zero, and the caster's bindings. */
final class CasterRasterState implements AutoCloseable {
    private static final int DRY_SURFACE_BINDING = DisplayShaderLayout.BLOCKS.indexOf("DrySurfaceFrame");

    private final int program, vao, drawFramebuffer, drawIndirectBuffer;
    private final float viewportX, viewportY, viewportWidth, viewportHeight;
    private final int scissorX, scissorY, scissorWidth, scissorHeight;
    private final boolean scissorTest, depthTest, depthWrite, cullFace, polygonOffsetFill, rasterizerDiscard;
    private final int depthFunc, clipOrigin, clipDepthMode;
    private final double depthNear, depthFar;
    private final boolean blend, writeRed, writeGreen, writeBlue, writeAlpha;
    private final int blendEquationRgb, blendEquationAlpha, blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha;
    private final int activeTexture, texture0, texture6, texture7, sampler0, sampler6, sampler7;
    private final int uniformBuffer, drySurfaceBuffer;
    private final long drySurfaceOffset, drySurfaceSize;

    CasterRasterState() {
        program = glGetInteger(GL_CURRENT_PROGRAM);
        vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        drawFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        drawIndirectBuffer = glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        try (var stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocFloat(4);
            glGetFloati_v(GL_VIEWPORT, 0, viewport);
            viewportX = viewport.get(0);
            viewportY = viewport.get(1);
            viewportWidth = viewport.get(2);
            viewportHeight = viewport.get(3);
            var scissor = stack.mallocInt(4);
            glGetIntegeri_v(GL_SCISSOR_BOX, 0, scissor);
            scissorX = scissor.get(0);
            scissorY = scissor.get(1);
            scissorWidth = scissor.get(2);
            scissorHeight = scissor.get(3);
            var depthRange = stack.mallocDouble(2);
            glGetDoublei_v(GL_DEPTH_RANGE, 0, depthRange);
            depthNear = depthRange.get(0);
            depthFar = depthRange.get(1);
            var colorMask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, colorMask);
            writeRed = colorMask.get(0) != 0;
            writeGreen = colorMask.get(1) != 0;
            writeBlue = colorMask.get(2) != 0;
            writeAlpha = colorMask.get(3) != 0;
        }
        scissorTest = glIsEnabledi(GL_SCISSOR_TEST, 0);
        depthTest = glIsEnabled(GL_DEPTH_TEST);
        depthWrite = glGetBoolean(GL_DEPTH_WRITEMASK);
        depthFunc = glGetInteger(GL_DEPTH_FUNC);
        cullFace = glIsEnabled(GL_CULL_FACE);
        polygonOffsetFill = glIsEnabled(GL_POLYGON_OFFSET_FILL);
        rasterizerDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
        clipOrigin = glGetInteger(GL_CLIP_ORIGIN);
        clipDepthMode = glGetInteger(GL_CLIP_DEPTH_MODE);
        blend = glIsEnabledi(GL_BLEND, 0);
        blendEquationRgb = glGetIntegeri(GL_BLEND_EQUATION_RGB, 0);
        blendEquationAlpha = glGetIntegeri(GL_BLEND_EQUATION_ALPHA, 0);
        blendSrcRgb = glGetIntegeri(GL_BLEND_SRC_RGB, 0);
        blendDstRgb = glGetIntegeri(GL_BLEND_DST_RGB, 0);
        blendSrcAlpha = glGetIntegeri(GL_BLEND_SRC_ALPHA, 0);
        blendDstAlpha = glGetIntegeri(GL_BLEND_DST_ALPHA, 0);
        activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        texture0 = glGetIntegeri(GL_TEXTURE_BINDING_2D, 0);
        texture6 = glGetIntegeri(GL_TEXTURE_BINDING_2D, 6);
        texture7 = glGetIntegeri(GL_TEXTURE_BINDING_2D, 7);
        sampler0 = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        sampler6 = glGetIntegeri(GL_SAMPLER_BINDING, 6);
        sampler7 = glGetIntegeri(GL_SAMPLER_BINDING, 7);
        uniformBuffer = glGetInteger(GL_UNIFORM_BUFFER_BINDING);
        drySurfaceBuffer = glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, DRY_SURFACE_BINDING);
        drySurfaceOffset = drySurfaceBuffer == 0 ? 0 : glGetInteger64i(GL_UNIFORM_BUFFER_START, DRY_SURFACE_BINDING);
        drySurfaceSize = drySurfaceBuffer == 0 ? 0 : glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, DRY_SURFACE_BINDING);
    }

    @Override
    public void close() {
        glUseProgram(program);
        glBindVertexArray(vao);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, drawIndirectBuffer);
        glViewportIndexedf(0, viewportX, viewportY, viewportWidth, viewportHeight);
        glScissorIndexed(0, scissorX, scissorY, scissorWidth, scissorHeight);
        if (scissorTest) glEnablei(GL_SCISSOR_TEST, 0);
        else glDisablei(GL_SCISSOR_TEST, 0);
        enable(GL_DEPTH_TEST, depthTest);
        glDepthFunc(depthFunc);
        glDepthMask(depthWrite);
        glDepthRangeIndexed(0, depthNear, depthFar);
        enable(GL_CULL_FACE, cullFace);
        enable(GL_POLYGON_OFFSET_FILL, polygonOffsetFill);
        enable(GL_RASTERIZER_DISCARD, rasterizerDiscard);
        glClipControl(clipOrigin, clipDepthMode);
        glColorMaski(0, writeRed, writeGreen, writeBlue, writeAlpha);
        blend(blendEquationRgb,blendEquationAlpha,blendSrcRgb,blendDstRgb,blendSrcAlpha,blendDstAlpha);
        if (blend) glEnablei(GL_BLEND, 0);
        else glDisablei(GL_BLEND, 0);

        // Binding texture zero via glBindTextureUnit would clear other targets on that unit.
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture0);
        glBindSampler(0, sampler0);
        glActiveTexture(GL_TEXTURE0 + 6);
        glBindTexture(GL_TEXTURE_2D, texture6);
        glBindSampler(6, sampler6);
        glActiveTexture(GL_TEXTURE0 + 7);
        glBindTexture(GL_TEXTURE_2D, texture7);
        glBindSampler(7, sampler7);
        glActiveTexture(activeTexture);

        if (drySurfaceSize > 0) glBindBufferRange(GL_UNIFORM_BUFFER, DRY_SURFACE_BINDING, drySurfaceBuffer, drySurfaceOffset, drySurfaceSize);
        else glBindBufferBase(GL_UNIFORM_BUFFER, DRY_SURFACE_BINDING, drySurfaceBuffer);
        // The indexed binds also change the generic binding.
        glBindBuffer(GL_UNIFORM_BUFFER, uniformBuffer);
    }

    static void blend(int rgb,int alpha,int src,int dst,int srcAlpha,int dstAlpha){
        var caps=org.lwjgl.opengl.GL.getCapabilities();
        if(caps.glBlendEquationSeparatei!=0 && caps.glBlendFuncSeparatei!=0){
            glBlendEquationSeparatei(0,rgb,alpha);
            glBlendFuncSeparatei(0,src,dst,srcAlpha,dstAlpha);
        }else if(caps.GL_ARB_draw_buffers_blend){
            org.lwjgl.opengl.ARBDrawBuffersBlend.glBlendEquationSeparateiARB(0,rgb,alpha);
            org.lwjgl.opengl.ARBDrawBuffersBlend.glBlendFuncSeparateiARB(0,src,dst,srcAlpha,dstAlpha);
        }else throw new IllegalStateException("Caster transmission requires independent blending");
    }
    private static void enable(int capability, boolean enabled) {
        if (enabled) glEnable(capability);
        else glDisable(capability);
    }
}
