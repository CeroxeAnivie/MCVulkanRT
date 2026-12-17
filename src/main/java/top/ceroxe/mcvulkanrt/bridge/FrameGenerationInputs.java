package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

import static org.lwjgl.opengl.GL45C.*;

/** Render-thread input capture for the experimental GL-to-DXGI FG path. */
public final class FrameGenerationInputs {
    private static final Matrix4f projection = new Matrix4f();
    private static final Matrix4f previousProjectionView = new Matrix4f();
    private static final Matrix4f projectionView = new Matrix4f();
    private static final Matrix4f inverse = new Matrix4f();
    private static final Matrix4f reprojection = new Matrix4f();
    private static final Matrix4f rotationInverse = new Matrix4f();
    private static final float[] scratch = new float[16];
    private static final float[] frameConstants = new float[80];
    private static Object previousWorld;
    private static Vec3 previousPosition;
    private static int program, depth, motion, hudless, width, height;
    private static boolean worldCaptured, hudCaptured, failed;

    private FrameGenerationInputs() {}

    public static void begin() {
        if (!hudCaptured) invalidate();
        worldCaptured = hudCaptured = false;
    }

    static void invalidate() {
        previousWorld = null;
        previousPosition = null;
        worldCaptured = hudCaptured = false;
    }

    public static void projection(Matrix4f value) { projection.set(value); }

    public static void captureWorld(Minecraft client, RenderTarget target, CameraRenderState camera) {
        // LevelRenderer has returned, so worldPresented describes the current raster frame.
        if (failed || !TerrainBridge.worldPresented()) {
            invalidate();
            return;
        }
        var screen = client.gui.screen();
        if (client.level == null || client.isPaused() || (screen != null && !(screen instanceof ChatScreen)) || camera.isPanoramicMode
                || !FrameDeliveryProbe.canCapture(target.width, target.height)
                || !(target.getDepthTexture() instanceof GlTexture source)) {
            invalidate();
            return;
        }
        try {
            boolean resized = width != target.width || height != target.height;
            ensureTextures(target);
            Vec3 position = camera.pos;
            boolean reset = resized || previousWorld != client.level || previousPosition == null
                    || position.distanceToSqr(previousPosition) > 64;
            projection.mul(camera.viewRotationMatrix, projectionView);
            projectionView.invert(inverse);
            if (reset) reprojection.identity();
            else {
                // Work relative to the camera so distant coordinates do not lose sub-block precision.
                Vec3 delta = position.subtract(previousPosition);
                reprojection.set(previousProjectionView).translate((float) delta.x, (float) delta.y, (float) delta.z).mul(inverse);
            }
            dispatch(source.glId());
            projection.get(frameConstants, 0);
            projection.invert(inverse).get(frameConstants, 16);
            reprojection.get(frameConstants, 32);
            reprojection.invert(inverse).get(frameConstants, 48);
            camera.viewRotationMatrix.invert(rotationInverse);
            frameConstants[64] = (float) position.x;
            frameConstants[65] = (float) position.y;
            frameConstants[66] = (float) position.z;
            frameConstants[67] = rotationInverse.m00(); frameConstants[68] = rotationInverse.m01(); frameConstants[69] = rotationInverse.m02();
            frameConstants[70] = rotationInverse.m10(); frameConstants[71] = rotationInverse.m11(); frameConstants[72] = rotationInverse.m12();
            frameConstants[73] = -rotationInverse.m20(); frameConstants[74] = -rotationInverse.m21(); frameConstants[75] = -rotationInverse.m22();
            frameConstants[76] = Camera.PROJECTION_Z_NEAR;
            frameConstants[77] = camera.depthFar;
            frameConstants[78] = (float) (2 * Math.atan(1 / Math.abs(projection.m11())));
            frameConstants[79] = reset ? 1 : 0;
            previousProjectionView.set(projectionView);
            previousWorld = client.level;
            previousPosition = position;
            worldCaptured = true;
        } catch (LinkageError | RuntimeException error) {
            fail(error);
        }
    }

    public static void captureHudless(RenderTarget target) {
        if (!worldCaptured || !(target.getColorTexture() instanceof GlTexture color)) return;
        try {
            glCopyImageSubData(color.glId(), GL_TEXTURE_2D, 0, 0, 0, 0,
                    hudless, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
            hudCaptured = true;
        } catch (LinkageError | RuntimeException error) {
            fail(error);
        }
    }

    private static void fail(Throwable error) {
        failed = true;
        LoggerFactory.getLogger(FrameGenerationInputs.class).warn("Frame generation input capture failed", error);
        release();
    }

    static boolean ready(int w, int h) {
        return hudCaptured && width == w && height == h && TerrainBridge.worldPresented()
                && previousWorld == Minecraft.getInstance().level;
    }
    static int depth() { return depth; }
    static int motion() { return motion; }
    static int hudless() { return hudless; }
    static float[] constants() { return frameConstants; }

    public static void release() {
        if (program != 0) glDeleteProgram(program);
        if (depth != 0) glDeleteTextures(depth);
        if (motion != 0) glDeleteTextures(motion);
        if (hudless != 0) glDeleteTextures(hudless);
        program = depth = motion = hudless = width = height = 0;
        invalidate();
    }

    private static void ensureTextures(RenderTarget target) {
        if (program == 0) program = compile();
        if (width == target.width && height == target.height) return;
        if (depth != 0) glDeleteTextures(depth);
        if (motion != 0) glDeleteTextures(motion);
        if (hudless != 0) glDeleteTextures(hudless);
        width = target.width;
        height = target.height;
        depth = texture(GL_R32F);
        motion = texture(GL_RG16F);
        int format = glGetTextureLevelParameteri(((GlTexture)target.getColorTexture()).glId(), 0, GL_TEXTURE_INTERNAL_FORMAT);
        hudless = texture(format);
    }

    private static int texture(int format) {
        int result = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(result, 1, format, width, height);
        return result;
    }

    private static void dispatch(int source) {
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int previousSampler = glGetInteger(GL_SAMPLER_BINDING);
        try {
            glUseProgram(program);
            glBindTexture(GL_TEXTURE_2D, source);
            glBindSampler(0, 0);
            glBindImageTexture(0, depth, 0, false, 0, GL_WRITE_ONLY, GL_R32F);
            glBindImageTexture(1, motion, 0, false, 0, GL_WRITE_ONLY, GL_RG16F);
            glUniformMatrix4fv(0, false, reprojection.get(scratch));
            glDispatchCompute((width + 15) / 16, (height + 15) / 16, 1);
            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT);
        } finally {
            glBindImageTexture(0, 0, 0, false, 0, GL_WRITE_ONLY, GL_R32F);
            glBindImageTexture(1, 0, 0, false, 0, GL_WRITE_ONLY, GL_RG16F);
            glBindSampler(0, previousSampler);
            glBindTexture(GL_TEXTURE_2D, previousTexture);
            glActiveTexture(activeTexture);
            glUseProgram(oldProgram);
        }
    }

    private static int compile() {
        return PrecompiledDisplayShaders.loadComputeProgram("frame_generation_motion");
    }
}
