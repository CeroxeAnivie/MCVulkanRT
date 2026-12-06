package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlBackend;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.shaders.GpuDebugOptions;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Unit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class PhotographicLutGpuTest {
    private static final int EDGE = 4, WIDTH = 64, HEIGHT = 27;
    // Twelve values cubed cover endpoints, slice boundaries and fractional positions on all three axes.
    private static final int[] LEVELS = {0, 1, 42, 84, 85, 86, 128, 169, 170, 171, 254, 255};
    @TempDir Path pack;
    private int controls, meter, linear, source;
    private final int[] scene = new int[WIDTH * HEIGHT];

    @Test void resourcePackThroughPackagedSensorShader() throws Exception {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "Photographic LUT", 0, 0);
        try {
            assertNotEquals(0L, window);
            if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
            var device = new GlBackend().createDevice(window, (id, stage) -> null, new GpuDebugOptions(0, false, false, false), () -> {});
            try (var resources = new CountingResources(); var lut = new PhotographicLut(() -> resources)) {
                setup();
                var png = pack.resolve("assets/mcvulkanrt/textures/camera/color_lut.png");
                Files.createDirectories(png.getParent());
                reload(resources);
                for (int grade = 0; grade <= 6; grade++) assertNull(lut.select(device, grade));
                assertEquals(0, resources.lookups);
                assertEquals(0, resources.registrations);
                assertNull(lut.select(device, 7));
                assertNull(lut.select(device, 7));
                assertEquals(1, resources.registrations);
                assertEquals(1, resources.lookups, "cache a missing LUT");

                writeStrip(png, true);
                reload(resources);
                var identity = lut.select(device, 7);
                assertNotNull(identity);
                assertSame(identity, lut.select(device, 7));
                assertEquals(2, resources.lookups);
                var neutral = draw(0, identity, 1);
                assertColors(scene, neutral);
                assertColors(neutral, draw(7, identity, 1));
                var grey = draw(6, identity, 1);

                writeStrip(png, false);
                reload(resources);
                assertTrue(identity.isClosed());
                var custom = lut.select(device, 7);
                assertNotNull(custom);
                assertArrayEquals(neutral, draw(0, custom, 1));
                assertArrayEquals(grey, draw(6, custom, 1));
                assertGraded(draw(7, custom, 1), 1);
                assertGraded(draw(7, custom, 2), 2);

                assertNull(lut.select(device, 6));
                assertTrue(custom.isClosed());
                reload(resources);
                assertEquals(3, resources.lookups, "reload while deselected must not load the LUT");
                ImageIO.write(new BufferedImage(13, 7, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
                assertNull(lut.select(device, 7));
                Files.writeString(png, "not a PNG");
                reload(resources);
                assertNull(lut.select(device, 7));
                writeStrip(png, true);
                reload(resources);
                assertColors(scene, draw(7, lut.select(device, 7), 1));
                for (int cycle = 0; cycle < 3; cycle++) {
                    var active = lut.select(device, 7);
                    assertNotNull(active);
                    assertNull(lut.select(device, 0));
                    assertTrue(active.isClosed());
                    var reopened = lut.select(device, 7);
                    lut.close();
                    assertTrue(reopened.isClosed());
                    int lookups = resources.lookups;
                    reload(resources);
                    assertEquals(lookups, resources.lookups);
                }
                Files.delete(png);
                reload(resources);
                assertNull(lut.select(device, 7));
                assertEquals(1, resources.registrations, "deselection, close and pack reload share the original listener");
                assertEquals(GL_NO_ERROR, glGetError());
            } finally { device.close(); }
        } finally {
            GL.setCapabilities(null);
            GLFW.glfwMakeContextCurrent(0);
            if (window != 0) GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static final class CountingResources extends ReloadableResourceManager {
        int lookups, registrations;
        CountingResources() { super(PackType.CLIENT_RESOURCES); }
        @Override public void registerReloadListener(PreparableReloadListener listener) {
            registrations++;
            super.registerReloadListener(listener);
        }
        @Override public Optional<Resource> getResource(Identifier id) {
            if (id.equals(PhotographicLut.RESOURCE)) lookups++;
            return super.getResource(id);
        }
    }

    private void reload(CountingResources resources) {
        var info = new PackLocationInfo("graded", Component.literal("Graded"), PackSource.DEFAULT, Optional.empty());
        resources.createReload(Runnable::run, Runnable::run, CompletableFuture.completedFuture(Unit.INSTANCE),
                List.of(new PathPackResources(info, pack))).done().join();
    }

    private static int node(int r, int g, int b, int channel) {
        return switch (channel) {
            case 0 -> (b * 73 + r * g * 21) & 255;
            case 1 -> (r * 83 + g * b * 37) & 255;
            default -> (g * 67 + r * b * 19) & 255;
        };
    }

    private static void writeStrip(Path file, boolean identity) throws Exception {
        var image = new BufferedImage(EDGE * EDGE, EDGE, BufferedImage.TYPE_INT_ARGB);
        for (int b = 0; b < EDGE; b++) for (int g = 0; g < EDGE; g++) for (int r = 0; r < EDGE; r++) {
            int rgb = identity ? (r * 85 << 16 | g * 85 << 8 | b * 85)
                    : (node(r,g,b,0) << 16 | node(r,g,b,1) << 8 | node(r,g,b,2));
            image.setRGB(b * EDGE + r, g, 0x66000000 | rgb); // Alpha must not change the mapping.
        }
        assertTrue(ImageIO.write(image, "png", file.toFile()));
    }

    private void setup() {
        int program = glCreateProgram();
        for (var stage : new ShaderType[]{ShaderType.VERTEX, ShaderType.FRAGMENT}) {
            var id = Identifier.fromNamespaceAndPath("mcvulkanrt", stage == ShaderType.VERTEX ? "core/screenquad" : "core/sensor_finish");
            glAttachShader(program, PrecompiledDisplayShaders.loadOpenGl(id, stage, ShaderDefines.EMPTY).getShaderId());
        }
        glLinkProgram(program);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
        glUseProgram(program);
        glBindVertexArray(glCreateVertexArrays());
        int fbo = glCreateFramebuffers();
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, texture(GL_RGBA8, WIDTH, HEIGHT), 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        glViewport(0, 0, WIDTH, HEIGHT);
        controls = glCreateBuffers();
        glNamedBufferData(controls, 48, GL_STREAM_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER, DisplayShaderLayout.BLOCKS.indexOf("SensorFrame"), controls);
        linear = glCreateSamplers();
        glSamplerParameteri(linear, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glSamplerParameteri(linear, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glSamplerParameteri(linear, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(linear, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        source = texture(GL_RGBA8, WIDTH, HEIGHT);
        int i = 0;
        for (int b : LEVELS) for (int g : LEVELS) for (int r : LEVELS) scene[i++] = r | g << 8 | b << 16 | 0xff000000;
        glTextureSubImage2D(source, 0, 0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_INT_8_8_8_8_REV, scene);
        meter = texture(GL_RGBA32F, 2, 1);
    }

    private static int texture(int format, int w, int h) {
        int tex = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex, 1, format, w, h);
        return tex;
    }

    private void bind(String sampler, int tex) {
        int slot = DisplayShaderLayout.samplerSlot(sampler);
        glBindTextureUnit(slot, tex);
        glBindSampler(slot, linear);
    }

    private int[] draw(int grade, GpuTextureView lut, float gain) {
        bind("InSampler", source);
        bind("NativeSampler", meter);
        bind("HistorySampler", source);
        bind("SceneSampler", source);
        bind("DepthSampler", ((GlTextureView) lut).glId());
        glClearTexImage(meter, 0, GL_RGBA, GL_FLOAT, new float[]{0, gain, 1, 1});
        float[] uniform = new float[12];
        uniform[8] = grade;
        glNamedBufferSubData(controls, 0, uniform);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        int[] pixels = new int[scene.length];
        glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
        return pixels;
    }

    private static void assertColors(int[] expected, int[] actual) {
        for (int i = 0; i < expected.length; i++) for (int c = 0; c < 3; c++) {
            assertEquals((expected[i] >>> (8*c)) & 255, (actual[i] >>> (8*c)) & 255, 1.0, "pixel " + i + " channel " + c);
        }
    }

    private void assertGraded(int[] actual, float gain) {
        // Independent eight-corner interpolation of the authored lattice, after exposure and display encoding.
        for (int i = 0; i < scene.length; i++) {
            double[] pos = new double[3];
            int[] base = new int[3];
            for (int c = 0; c < 3; c++) {
                double s = ((scene[i] >>> (8*c)) & 255) / 255.;
                double light = s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4);
                light = light * gain / (1 + light * Math.max(0, gain - 1));
                pos[c] = (EDGE-1) * (light <= .0031308 ? 12.92*light : 1.055*Math.pow(light, 1/2.4)-.055);
                base[c] = Math.min(EDGE-2, (int)pos[c]);
                pos[c] -= base[c];
            }
            for (int c = 0; c < 3; c++) {
                double expected = 0;
                for (int b=0; b<2; b++) for (int g=0; g<2; g++) for (int r=0; r<2; r++) {
                    double weight = (r==0?1-pos[0]:pos[0]) * (g==0?1-pos[1]:pos[1]) * (b==0?1-pos[2]:pos[2]);
                    expected += weight * node(base[0]+r, base[1]+g, base[2]+b, c);
                }
                assertEquals(expected, (actual[i] >>> (8*c)) & 255, 2, "pixel " + i + " channel " + c);
            }
        }
    }
}
