package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.shaders.ShaderType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;
import static top.ceroxe.mcvulkanrt.bridge.PhotoOpticsLens.*;

/** Draw the packaged shader against known color, reverse depth and metering inputs, then read its actual pixels. */
@Tag("native")
class PhotoOpticsGpuTest {
    private static final int W = 480, H = 270, X = 410, Y = H / 2;
    private static final int WHITE = 0xffffffff, BLACK = 0xff000000;
    private static final float NEAR = .05f, FAR = 640;
    private int scene, depth, meter, ubo, fbo, output, ghost;
    private long window;
    private final int[] colors = new int[W * H];
    private final ByteBuffer frame = ByteBuffer.allocateDirect(FRAME_BYTES).order(ByteOrder.nativeOrder());

    @BeforeEach void openContext() {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        window = GLFW.glfwCreateWindow(W, H, "Photo optics test", 0, 0);
        assertNotEquals(0L, window);
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        setup();
    }

    @AfterEach void closeContext() {
        GL.setCapabilities(null);
        GLFW.glfwMakeContextCurrent(0);
        if (window != 0) GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate(); // The isolated context owns all fixture objects.
    }

    @Test void lensPatterns() {
        projectionAndFalloff();
        focusAndMeter();
        doNotSpreadAnInFocusForegroundIntoTheBackground();
        apertureShapeAndStreak();
        assertEquals(GL_NO_ERROR, glGetError());
    }

    @Test void aCompactHighlightProducesDifferentCoatedReflectionsOnTheOppositeSide() {
        Arrays.fill(colors, BLACK);
        putSpot(X, Y, 5, WHITE);
        uploadColors(); constantDepth(3);
        var warm = draw(PORTRAIT, 3, 5.6f, false);
        var green = draw(SWIRL, 3, 5.6f, false);
        int warmX = Math.round(W/2f - .46f * (X-W/2f));
        int greenX = Math.round(W/2f - .88f * (X-W/2f));
        int warmPeak = brightest(warm, warmX), greenPeak = brightest(green, greenX);
        assertTrue((warmPeak & 255) > (warmPeak >>> 16 & 255) + 6, "warm primary reflection");
        assertTrue((greenPeak >>> 8 & 255) > (greenPeak & 255) + 6, "green primary reflection");
        assertEquals(0, brightest(warm, greenX) & 0xffffff);
        assertEquals(0, brightest(green, warmX) & 0xffffff);
        Arrays.fill(colors, BLACK); uploadColors();
        assertEquals(0, brightest(draw(SWIRL, 3, 5.6f, false), greenX) & 0xffffff, "removed source must leave no reflected light");
    }

    private static int brightest(int[] image, int cx) {
        int best = 0, peak = -1;
        for (int y = Y - 4; y <= Y + 4; y++) for (int x = cx - 4; x <= cx + 4; x++) {
            int p = image[y*W+x], sum = (p&255)+(p>>>8&255)+(p>>>16&255);
            if (sum > peak) { peak = sum; best = p; }
        }
        return best;
    }

    @Test void anamorphicSpotsStayUprightAndOnlyBrightSourcesMakeCoolHorizontalStreaks() {
        constantDepth(3);
        int cx = W / 2, cy = H / 4;
        Arrays.fill(colors, BLACK);
        // Neutral spots below the streak threshold isolate the defocus kernel on two different field axes.
        putSpot(cx, cy, 1, 0xff999999);
        putSpot(X, Y, 1, 0xff999999);
        uploadColors();
        var elongated = draw(ANAMORPHIC, 7, 1.4f, false);
        for (var spot : new Spot[]{measure(elongated, cx, cy), measure(elongated, X, Y)}) {
            assertTrue(spot.verticalVariance > 3 * spot.horizontalVariance, spot.toString());
        }
        assertEquals(0, red(elongated, X + 12, Y));

        whiteOnBlack();
        var streak = draw(ANAMORPHIC, 3, 1.4f, false);
        var neutral = draw(SOFT_PUPIL, 3, 1.4f, false);
        for (int dx : new int[]{-12, 12}) {
            int pixel = streak[Y * W + X + dx];
            int r = pixel & 255, g = (pixel >>> 8) & 255, b = (pixel >>> 16) & 255;
            assertTrue(b > g + 3 && g > r + 3, Integer.toHexString(pixel));
            assertEquals(0, red(streak, X, Y + dx));
            assertEquals(0, red(neutral, X + dx, Y));
        }
        assertEquals(GL_NO_ERROR, glGetError());
    }

    @Test void portraitPupilFeathersRoundDisksAndStoppingDownRestoresTheFieldEdge() {
        constantDepth(3);
        int cx = W / 2, cy = H / 2;
        Arrays.fill(colors, BLACK);
        putSpot(cx, cy, 1, WHITE);
        uploadColors();
        var soft = measure(draw(SOFT_PUPIL, 7, 1.4f, false), cx, cy);
        var hard = measure(draw(PORTRAIT, 7, 1.4f, false), cx, cy);
        assertEquals(1, soft.horizontalVariance / soft.verticalVariance, .15, soft.toString());
        assertTrue(soft.rimFraction < .72 * hard.rimFraction, soft + " vs " + hard);

        Arrays.fill(colors, 0xffb0b0b0);
        uploadColors();
        var open = draw(SOFT_PUPIL, 3, 1.4f, false);
        var intermediate = draw(SOFT_PUPIL, 3, 2.8f, false);
        var stopped = draw(SOFT_PUPIL, 3, 8, false);
        assertEquals(red(open, cx, cy), red(stopped, cx, cy));
        assertTrue(red(intermediate, 3, 3) > red(open, 3, 3) + 22);
        assertTrue(red(stopped, 3, 3) > red(intermediate, 3, 3) + 6);
        assertTrue(red(stopped, cx, cy) - red(stopped, 3, 3) < 8);
        glClearTexImage(meter, 0, GL_RGBA, GL_FLOAT, new float[]{0, 0, 8, 1});
        assertArrayEquals(stopped, draw(SOFT_PUPIL, 3, 1.4f, true));
        assertEquals(GL_NO_ERROR, glGetError());
    }

    private record Spot(double horizontalVariance, double verticalVariance, double rimFraction) { }

    private static Spot measure(int[] image, int cx, int cy) {
        double light = 0, xx = 0, yy = 0, rim = 0;
        for (int y = -12; y <= 12; y++) for (int x = -12; x <= 12; x++) {
            double encoded = red(image, cx + x, cy + y) / 255.0;
            double energy = encoded < .04045 ? encoded / 12.92 : Math.pow((encoded + .055) / 1.055, 2.4);
            light += energy;
            xx += energy * x * x;
            yy += energy * y * y;
            if (x*x + y*y >= 16) rim += energy;
        }
        assertTrue(light > 0);
        return new Spot(xx / light, yy / light, rim / light);
    }

    private void setup() {
        int program = glCreateProgram();
        for (var stage : new ShaderType[]{ShaderType.VERTEX, ShaderType.FRAGMENT}) {
            var id = Identifier.fromNamespaceAndPath("mcvulkanrt", stage == ShaderType.VERTEX ? "core/screenquad" : "core/photo_optics");
            glAttachShader(program, PrecompiledDisplayShaders.loadOpenGl(id, stage, ShaderDefines.EMPTY).getShaderId());
        }
        glLinkProgram(program);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
        glUseProgram(program);
        glBindVertexArray(glCreateVertexArrays());
        fbo = glCreateFramebuffers();
        output = texture(GL_RGBA8, W, H, GL_NEAREST);
        ghost = texture(GL_RGBA8, Math.ceilDiv(W, 4), Math.ceilDiv(H, 4), GL_LINEAR);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, output, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckNamedFramebufferStatus(fbo, GL_FRAMEBUFFER));
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, W, H);
        scene = texture(GL_RGBA8, W, H, GL_LINEAR);
        depth = texture(GL_DEPTH_COMPONENT32F, W, H, GL_NEAREST);
        meter = texture(GL_RGBA32F, 1, 1, GL_NEAREST);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("InSampler"), scene);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("DepthSampler"), depth);
        glBindTextureUnit(DisplayShaderLayout.samplerSlot("NativeSampler"), meter);
        ubo = glCreateBuffers();
        glNamedBufferData(ubo, FRAME_BYTES, GL_STREAM_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER, DisplayShaderLayout.BLOCKS.indexOf("PhotoOpticsFrame"), ubo);
    }

    private static int texture(int format, int w, int h, int filter) {
        int tex = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex, 1, format, w, h);
        glTextureParameteri(tex, GL_TEXTURE_MIN_FILTER, filter);
        glTextureParameteri(tex, GL_TEXTURE_MAG_FILTER, filter);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    private int[] draw(PhotoOpticsLens lens, int focus, float fStop, boolean metered) {
        float tanY = (float) Math.tan(Math.toRadians(lens.worldFov(70)) * .5);
        for (int stage = 0; stage < 2; stage++) {
            boolean reflections = stage == 0;
            lens.writeFrame(frame, tanY * W / H, tanY, NEAR, FAR, focus, fStop, metered, reflections);
            glNamedBufferSubData(ubo, 0, frame);
            glBindTextureUnit(DisplayShaderLayout.samplerSlot("SceneSampler"), reflections ? scene : ghost);
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, reflections ? ghost : output, 0);
            glViewport(0, 0, reflections ? Math.ceilDiv(W, 4) : W, reflections ? Math.ceilDiv(H, 4) : H);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        int[] pixels = new int[W * H];
        glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
        return pixels;
    }

    private void projectionAndFalloff() {
        // Alpha is a horizontal coordinate ramp, independent of color attenuation or dispersion.
        for (int i = 0; i < colors.length; i++) colors[i] = ((i % W * 255 / (W - 1)) << 24) | 0x00ffffff;
        uploadColors();
        var wide = draw(WIDE, 0, 5.6f, false);
        var fish = draw(FISHEYE, 0, 5.6f, false);
        assertEquals(colors[Y * W + X] >>> 24, wide[Y * W + X] >>> 24);
        assertTrue((fish[Y * W + X] >>> 24) < (wide[Y * W + X] >>> 24) - 10);
        assertEquals(wide[Y * W + W / 2] >>> 24, fish[Y * W + W / 2] >>> 24, 1);
        assertTrue((fish[0] & 255) < (fish[Y * W + W / 2] & 255) - 25);
        // Recover the captured ray at the output's right edge. A barrel filter on a vanilla
        // capture could never sample this far beyond the vanilla horizontal frustum.
        double rightNdc = (fish[Y * W + W - 2] >>> 24) / 255.0 * 2 - 1;
        double slope = rightNdc * Math.tan(Math.toRadians(FISHEYE.worldFov(70)) / 2) * W / H;
        assertTrue(slope > Math.tan(Math.toRadians(35)) * W / H);

        for (int i = 0; i < colors.length; i++) colors[i] = i % W >= X ? WHITE : BLACK;
        uploadColors();
        int edge = draw(WIDE, 0, 5.6f, false)[Y * W + X - 1];
        assertTrue((edge & 255) > ((edge >>> 16) & 255) + 8, "an off-axis neutral edge should separate red and blue");
    }

    private void focusAndMeter() {
        whiteOnBlack();
        constantDepth(3);
        var focused = draw(PORTRAIT, 3, 1.4f, false);
        assertArrayEquals(focused, draw(PORTRAIT, 0, 1.4f, false), "center autofocus must match the 3-block plane");
        var open = draw(PORTRAIT, 7, 1.4f, false);
        var stopped = draw(PORTRAIT, 7, 16, false);
        assertTrue(red(focused, X, Y) > red(open, X, Y) + 30);
        assertTrue(red(stopped, X, Y) > red(open, X, Y) + 30);
        glClearTexImage(meter, 0, GL_RGBA, GL_FLOAT, new float[]{0, 0, 16, 1});
        assertArrayEquals(stopped, draw(PORTRAIT, 7, 1.4f, true));
        glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{0});
        assertArrayEquals(focused, draw(PORTRAIT, 7, 1.4f, false), "clear sky must be in focus at infinity");
    }

    private void doNotSpreadAnInFocusForegroundIntoTheBackground() {
        float[] depths = new float[W * H];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = i % W < W/2 ? WHITE : BLACK;
            depths[i] = reverseDepth(i % W < W/2 ? .75f : 32f);
        }
        uploadColors();
        glTextureSubImage2D(depth, 0, 0, 0, W, H, GL_DEPTH_COMPONENT, GL_FLOAT, depths);
        assertEquals(0, red(draw(PORTRAIT, 1, 1.4f, false), W / 2 + 1, Y));
    }

    private void apertureShapeAndStreak() {
        whiteOnBlack();
        constantDepth(3);
        var swirl = draw(SWIRL, 7, 1.4f, false);
        assertTrue(red(swirl, X, Y + 5) > red(swirl, X + 5, Y) + 10, "peripheral pupil must be tangent to the field");
        var diffusion = draw(DIFFUSION, 0, 5.6f, false);
        assertTrue(red(diffusion, X + 8, Y) > red(diffusion, X, Y + 8) + 10, "bright point must have a horizontal streak");
        assertTrue(red(diffusion, X, Y + 3) > 0, "short-range soft light must also spread vertically");
    }

    private void whiteOnBlack() {
        Arrays.fill(colors, BLACK);
        putSpot(X, Y, 2, WHITE);
        uploadColors();
    }

    private void putSpot(int cx, int cy, int radius, int rgba) {
        for (int y = cy - radius; y <= cy + radius; y++) Arrays.fill(colors, y * W + cx - radius, y * W + cx + radius + 1, rgba);
    }

    private void uploadColors() { glTextureSubImage2D(scene, 0, 0, 0, W, H, GL_RGBA, GL_UNSIGNED_INT_8_8_8_8_REV, colors); }
    private void constantDepth(float z) { glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{reverseDepth(z)}); }
    private static float reverseDepth(float z) { return (1/z - 1/FAR) / (1/NEAR - 1/FAR); }
    private static int red(int[] pixels, int x, int y) { return pixels[y * W + x] & 255; }
}
