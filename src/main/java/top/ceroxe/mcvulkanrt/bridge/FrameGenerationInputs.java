package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.slf4j.LoggerFactory;

import static org.lwjgl.opengl.GL45C.*;

/** Render-thread input capture for the experimental GL-to-DXGI FG path. */
public final class FrameGenerationInputs {
    public static final boolean ENABLED = FrameDeliveryProbe.FG_REQUESTED;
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
        worldCaptured = hudCaptured = false;
    }

    public static void projection(Matrix4f value) { projection.set(value); }

    public static void captureWorld(Minecraft client, RenderTarget target, CameraRenderState camera) {
        if (failed || client.level == null || client.isPaused() || client.gui.screen() != null
                || camera.isPanoramicMode || !FrameDeliveryProbe.canCapture(target.width, target.height)
                || !(target.getDepthTexture() instanceof GlTexture source)) {
            previousWorld = null;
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

    static boolean ready(int w, int h) { return hudCaptured && width == w && height == h; }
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
        previousWorld = null;
        previousPosition = null;
        begin();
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
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        try {
            glShaderSource(shader, """
                    #version 430 core
                    layout(local_size_x=16, local_size_y=16) in;
                    layout(binding=0) uniform sampler2D worldDepth;
                    layout(r32f, binding=0) writeonly uniform image2D fgDepth;
                    layout(rg16f, binding=1) writeonly uniform image2D fgMotion;
                    layout(location=0) uniform mat4 clipToPrevious;
                    void main() {
                        ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
                        ivec2 size = imageSize(fgDepth);
                        if (any(greaterThanEqual(pixel, size))) return;
                        float depth = texelFetch(worldDepth, pixel, 0).r;
                        vec2 ndc = (vec2(pixel) + 0.5) / vec2(size) * 2.0 - 1.0;
                        // Minecraft uses GL_LOWER_LEFT with zero-to-one reverse Z.
                        vec4 previous = clipToPrevious * vec4(ndc, depth, 1.0);
                        vec2 motion = previous.w > 0.00001
                                ? clamp((previous.xy / previous.w - ndc) * vec2(0.5, -0.5), -1.0, 1.0)
                                : vec2(0.0);
                        imageStore(fgDepth, pixel, vec4(depth));
                        imageStore(fgMotion, pixel, vec4(motion, 0.0, 0.0));
                    }
                    """);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) throw new IllegalStateException(glGetShaderInfoLog(shader));
            int result = glCreateProgram();
            glAttachShader(result, shader);
            glLinkProgram(result);
            if (glGetProgrami(result, GL_LINK_STATUS) == 0) {
                String error = glGetProgramInfoLog(result);
                glDeleteProgram(result);
                throw new IllegalStateException(error);
            }
            return result;
        } finally {
            glDeleteShader(shader);
        }
    }
}
