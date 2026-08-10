package top.ceroxe.mcvulkanrt.integration.capture;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * Diagnostic-only OpenGL replay of a real Minecraft capture-first IR snapshot.
 *
 * <p>This class deliberately lives in the test source set. It consumes only the immutable binary
 * IR and a dumped atlas image; it never opens Minecraft files, Minecraft classes, or the vanilla
 * PNG as a rendering input. The optional vanilla path is used only after replay has been written
 * to run the exact image oracle.</p>
 */
public final class RtMinecraftOpenGlReplay {
    private static final int DEFAULT_WIDTH = 2560;
    private static final int DEFAULT_HEIGHT = 1440;
    private static final int MAX_PIXELS = 16_777_216;

    private RtMinecraftOpenGlReplay() {
    }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        RtRenderIr ir = decode(options.irPath());
        validateIr(ir);

        if (!GLFW.glfwInit()) {
            throw new IllegalStateException("GLFW initialization failed; real IR replay is BLOCKED");
        }
        long window = 0L;
        int program = 0;
        int vao = 0;
        int vertexBuffer = 0;
        int indexBuffer = 0;
        int colorTexture = 0;
        int depthBuffer = 0;
        int framebuffer = 0;
        int lightmapTexture = 0;
        Atlas atlas = null;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(options.width(), options.height(),
                    "MCVulkanRT Minecraft IR replay", 0L, 0L);
            if (window == 0L) throw new IllegalStateException("hidden OpenGL window creation failed");
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            atlas = Atlas.load(options.atlasPath());
            RtMinecraftReplayEnvironment environment = loadEnvironment(options);
            program = createProgram();
            vao = GL30.glGenVertexArrays();
            vertexBuffer = GL15.glGenBuffers();
            indexBuffer = GL15.glGenBuffers();
            colorTexture = createColorTexture(options.width(), options.height());
            depthBuffer = createDepthBuffer(options.width(), options.height());
            framebuffer = createFramebuffer(colorTexture, depthBuffer);
            if (environment != null) lightmapTexture = createLightmapTexture(environment);

            render(ir, atlas, environment, lightmapTexture, options, program, vao, vertexBuffer,
                    indexBuffer, framebuffer);
            ByteBuffer pixels = BufferUtils.createByteBuffer(options.width() * options.height() * 4);
            GL11.glReadPixels(0, 0, options.width(), options.height(), GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels);
            GL11.glFinish();
            writePng(options.outputPath(), pixels, options.width(), options.height());
            long fingerprint = fingerprint(pixels);
            System.out.printf("MC_IMAGE_REPLAY_WRITTEN path=%s sections=%d vertices=%d fingerprint=0x%x%n",
                    options.outputPath(), ir.sections().size(), totalVertices(ir), fingerprint);
            if (options.vanillaPath() != null) {
                RtMinecraftImageOracle.Result result = environment == null
                        ? RtMinecraftImageOracle.compare(options.vanillaPath(), options.outputPath())
                        : RtMinecraftImageOracle.compareCovered(options.vanillaPath(), options.outputPath());
                System.out.printf("MC_IMAGE_ORACLE status=%s detail=%s pixels=%d fingerprint=0x%x%n",
                        result.status(), result.detail(), result.pixels(), result.actualFingerprint());
                if (result.status() != RtMinecraftImageOracle.Result.Status.PASS) {
                    throw new IllegalStateException("MC_IMAGE_ORACLE did not pass: " + result.detail());
                }
            }
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL error=" + error);
        } finally {
            if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
            if (depthBuffer != 0) GL30.glDeleteRenderbuffers(depthBuffer);
            if (colorTexture != 0) GL11.glDeleteTextures(colorTexture);
            if (lightmapTexture != 0) GL11.glDeleteTextures(lightmapTexture);
            if (atlas != null) GL11.glDeleteTextures(atlas.texture());
            if (indexBuffer != 0) GL15.glDeleteBuffers(indexBuffer);
            if (vertexBuffer != 0) GL15.glDeleteBuffers(vertexBuffer);
            if (vao != 0) GL30.glDeleteVertexArrays(vao);
            if (program != 0) GL20.glDeleteProgram(program);
            if (window != 0L) GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static RtRenderIr decode(Path path) throws IOException {
        try {
            return RtRenderIrCodec.decode(Files.readAllBytes(path));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("invalid capture-first IR: " + path, invalid);
        }
    }

    private static RtMinecraftReplayEnvironment loadEnvironment(Options options) throws IOException {
        if (options.environmentPath() == null) return null;
        if (!Files.isRegularFile(options.environmentPath())) {
            if (options.vanillaPath() != null) {
                throw new IOException("Minecraft replay environment is missing: "
                        + options.environmentPath());
            }
            return null;
        }
        try {
            return RtMinecraftReplayEnvironment.decode(Files.readAllBytes(options.environmentPath()));
        } catch (RuntimeException invalid) {
            throw new IOException("Minecraft replay environment is invalid: "
                    + options.environmentPath(), invalid);
        }
    }

    private static void validateIr(RtRenderIr ir) {
        if (ir.sections().isEmpty()) throw new IllegalArgumentException("IR contains no sections");
        for (int i = 0; i < ir.sections().size(); i++) {
            RtRenderIrSection section = ir.sections().get(i);
            RtVertexLayout layout = section.vertexLayout();
            if (layout.positionOffset() < 0 || layout.colorOffset() < 0 || layout.uvOffset() < 0
                    || layout.positionOffset() + 12 > layout.stride()
                    || layout.colorOffset() + 4 > layout.stride()
                    || layout.uvOffset() + 8 > layout.stride()) {
                throw new IllegalArgumentException("section " + i + " has no replayable position/color/UV layout");
            }
            long expected = (long) section.vertexStride() * section.vertexCount();
            if (expected != section.vertexBytes().remaining()) {
                throw new IllegalArgumentException("section " + i + " vertex byte count diverged");
            }
            if ((long) section.indexElementBytes() * section.indexCount()
                    != section.indexBytes().remaining()) {
                throw new IllegalArgumentException("section " + i + " index byte count diverged");
            }
        }
    }

    private static void render(
            RtRenderIr ir,
            Atlas atlas,
            RtMinecraftReplayEnvironment environment,
            int lightmapTexture,
            Options options,
            int program,
            int vao,
            int vertexBuffer,
            int indexBuffer,
            int framebuffer
    ) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, options.width(), options.height());
        GL11.glDisable(GL11.GL_BLEND);
        // Vanilla terrain pipelines cull back faces. Leaving culling disabled lets interior
        // section faces win the reversed-Z test and creates false covered pixels in the oracle.
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(GL11.GL_CCW);
        // Minecraft's Projection reverses near/far for a reversed-Z depth buffer. The vanilla
        // main target is cleared to 0 and all terrain pipelines use GREATER_OR_EQUAL. Using the
        // conventional OpenGL LESS/clear-1 pair here makes hidden section faces win the depth
        // test and produces a visually plausible but semantically different world.
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_GEQUAL);
        // Alpha zero is the explicit terrain coverage mask. The G1 image oracle compares exact
        // ARGB only where replay produced terrain; sky/cloud composition belongs to later gates.
        GL11.glClearColor(options.backgroundR(), options.backgroundG(), options.backgroundB(), 0.0F);
        GL11.glClearDepth(0.0D);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL20.glUseProgram(program);
        GL30.glBindVertexArray(vao);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlas.texture());
        int viewProjection = GL20.glGetUniformLocation(program, "viewProjection");
        int model = GL20.glGetUniformLocation(program, "model");
        int cameraPosition = GL20.glGetUniformLocation(program, "cameraPosition");
        int cutout = GL20.glGetUniformLocation(program, "cutout");
        int hasEnvironment = GL20.glGetUniformLocation(program, "hasEnvironment");
        int fogColor = GL20.glGetUniformLocation(program, "fogColor");
        int fogEnvironmentalStart = GL20.glGetUniformLocation(program, "fogEnvironmentalStart");
        int fogEnvironmentalEnd = GL20.glGetUniformLocation(program, "fogEnvironmentalEnd");
        int fogRenderDistanceStart = GL20.glGetUniformLocation(program, "fogRenderDistanceStart");
        int fogRenderDistanceEnd = GL20.glGetUniformLocation(program, "fogRenderDistanceEnd");
        int textureUnit = GL20.glGetUniformLocation(program, "atlas");
        int lightmapUnit = GL20.glGetUniformLocation(program, "lightmap");
        GL20.glUniform1i(textureUnit, 0);
        GL20.glUniform1i(lightmapUnit, 1);
        GL20.glUniform1i(hasEnvironment, environment == null ? 0 : 1);
        if (environment != null) {
            GL20.glUniform4f(fogColor, environment.fogColorR(), environment.fogColorG(),
                    environment.fogColorB(), environment.fogColorA());
            GL20.glUniform1f(fogEnvironmentalStart, environment.fogEnvironmentalStart());
            GL20.glUniform1f(fogEnvironmentalEnd, environment.fogEnvironmentalEnd());
            GL20.glUniform1f(fogRenderDistanceStart, environment.fogRenderDistanceStart());
            GL20.glUniform1f(fogRenderDistanceEnd, environment.fogRenderDistanceEnd());
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightmapTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
        GL20.glUniformMatrix4fv(viewProjection, false, ir.camera().viewProjection());
        GL20.glUniform3f(cameraPosition, (float) ir.camera().x(), (float) ir.camera().y(),
                (float) ir.camera().z());

        for (RtRenderIrSection section : ir.sections()) {
            ByteBuffer vertices = section.vertexBytes().duplicate().order(section.vertexBytes().order());
            if (section.indexCount() == 0) {
                vertices = expandQuads(vertices, section.vertexCount(), section.vertexStride());
            }
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertices, GL15.GL_STREAM_DRAW);
            RtVertexLayout layout = section.vertexLayout();
            int stride = section.vertexStride();
            GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, stride, layout.positionOffset());
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(1, 4, GL11.GL_UNSIGNED_BYTE, true, stride, layout.colorOffset());
            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, stride, layout.uvOffset());
            GL20.glEnableVertexAttribArray(2);
            if (layout.lightOffset() >= 0) {
                GL30.glVertexAttribIPointer(3, 2, GL11.GL_SHORT, stride, layout.lightOffset());
                GL20.glEnableVertexAttribArray(3);
            } else {
                GL20.glDisableVertexAttribArray(3);
            }
            GL20.glUniformMatrix4fv(model, false, section.transform().matrix());
            GL20.glUniform1i(cutout, section.rasterSemantic() == RtRasterSemantic.CUTOUT ? 1 : 0);
            if (section.indexCount() == 0) {
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, section.vertexCount() / 4 * 6);
            } else {
                ByteBuffer indices = section.indexBytes().duplicate().order(ByteOrder.nativeOrder());
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_STREAM_DRAW);
                int type = section.indexElementBytes() == 2 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT;
                GL11.glDrawElements(GL11.GL_TRIANGLES, section.indexCount(), type, 0L);
            }
        }
        GL11.glFinish();
        checkFramebufferError();
    }

    private static ByteBuffer expandQuads(ByteBuffer source, int vertexCount, int stride) {
        if (vertexCount % 4 != 0) {
            throw new IllegalArgumentException("non-indexed terrain vertex count is not quad-aligned: "
                    + vertexCount);
        }
        ByteBuffer expanded = ByteBuffer.allocateDirect(Math.multiplyExact(vertexCount / 4 * 6, stride))
                .order(source.order());
        for (int quad = 0; quad < vertexCount; quad += 4) {
            copyVertex(source, expanded, quad, stride);
            copyVertex(source, expanded, quad + 1, stride);
            copyVertex(source, expanded, quad + 2, stride);
            copyVertex(source, expanded, quad, stride);
            copyVertex(source, expanded, quad + 2, stride);
            copyVertex(source, expanded, quad + 3, stride);
        }
        expanded.flip();
        return expanded;
    }

    private static void copyVertex(ByteBuffer source, ByteBuffer target, int vertex, int stride) {
        int offset = Math.multiplyExact(vertex, stride);
        ByteBuffer copy = source.duplicate();
        copy.position(offset).limit(offset + stride);
        target.put(copy);
    }

    private static int createColorTexture(int width, int height) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        return texture;
    }

    private static int createLightmapTexture(RtMinecraftReplayEnvironment environment) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(16 * 16 * 4);
        // OpenGL texture coordinate zero addresses the first uploaded row. UV2's sky axis is
        // therefore written in ascending order, unlike the PNG atlas upload below.
        for (int sky = 0; sky < 16; sky++) {
            for (int block = 0; block < 16; block++) {
                float[] color = lightmapColor(environment, block, sky);
                pixels.put((byte) channel(color[0]));
                pixels.put((byte) channel(color[1]));
                pixels.put((byte) channel(color[2]));
                pixels.put((byte) 0xff);
            }
        }
        pixels.flip();
        int texture = GL11.glGenTextures();
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 16, 16, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        return texture;
    }

    private static float[] lightmapColor(RtMinecraftReplayEnvironment in, int block, int sky) {
        float blockLevel = block / 15.0F;
        float skyLevel = sky / 15.0F;
        float blockBrightness = brightness(blockLevel) * in.blockFactor();
        float skyBrightness = brightness(skyLevel) * in.skyFactor();
        float r = Math.max(in.ambientColorR(), in.nightVisionColorR()
                * in.nightVisionEffectIntensity());
        float g = Math.max(in.ambientColorG(), in.nightVisionColorG()
                * in.nightVisionEffectIntensity());
        float b = Math.max(in.ambientColorB(), in.nightVisionColorB()
                * in.nightVisionEffectIntensity());
        r += in.skyLightColorR() * skyBrightness;
        g += in.skyLightColorG() * skyBrightness;
        b += in.skyLightColorB() * skyBrightness;
        float mix = 0.9F * square(2.0F * blockLevel - 1.0F);
        r += lerp(in.blockLightTintR(), 1.0F, mix) * blockBrightness;
        g += lerp(in.blockLightTintG(), 1.0F, mix) * blockBrightness;
        b += lerp(in.blockLightTintB(), 1.0F, mix) * blockBrightness;
        float boss = in.bossOverlayWorldDarkening();
        r = lerp(r, r * 0.7F, boss) - in.darknessEffectScale();
        g = lerp(g, g * 0.6F, boss) - in.darknessEffectScale();
        b = lerp(b, b * 0.6F, boss) - in.darknessEffectScale();
        r = clamp01(r);
        g = clamp01(g);
        b = clamp01(b);
        float max = Math.max(r, Math.max(g, b));
        if (max > 0.0F) {
            float inverted = 1.0F - max;
            float scaled = 1.0F - square(square(inverted));
            float scale = scaled / max;
            r = lerp(r, r * scale, in.brightness());
            g = lerp(g, g * scale, in.brightness());
            b = lerp(b, b * scale, in.brightness());
        }
        return new float[]{r, g, b};
    }

    private static float brightness(float level) {
        return level / (4.0F - 3.0F * level);
    }

    private static float square(float value) {
        return value * value;
    }

    private static float lerp(float from, float to, float amount) {
        return from + amount * (to - from);
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static int channel(float value) {
        return Math.round(clamp01(value) * 255.0F);
    }

    private static int createDepthBuffer(int width, int height) {
        int buffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, buffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH_COMPONENT24, width, height);
        return buffer;
    }

    private static int createFramebuffer(int colorTexture, int depthBuffer) {
        int framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D, colorTexture, 0);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_RENDERBUFFER, depthBuffer);
        checkFramebufferError();
        return framebuffer;
    }

    private static void checkFramebufferError() {
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("OpenGL replay framebuffer incomplete: 0x"
                    + Integer.toHexString(status));
        }
    }

    private static int createProgram() {
        int vertex = compile(GL20.GL_VERTEX_SHADER, "#version 330 core\n"
                + "layout(location=0) in vec3 position;\n"
                + "layout(location=1) in vec4 color;\n"
                + "layout(location=2) in vec2 uv;\n"
                + "layout(location=3) in ivec2 lightCoords;\n"
                + "uniform mat4 viewProjection; uniform mat4 model; uniform vec3 cameraPosition;\n"
                + "uniform sampler2D lightmap; uniform int hasEnvironment;\n"
                + "out vec4 vertexColor; out vec2 vertexUv; out vec3 relativePosition;\n"
                + "void main(){ vec4 world=model*vec4(position,1.0);"
                + " relativePosition=world.xyz-cameraPosition;"
                + " gl_Position=viewProjection*vec4(relativePosition,1.0);"
                + " vertexColor=color;"
                + " if(hasEnvironment!=0){ vertexColor*=texture(lightmap, clamp(vec2(lightCoords)/256.0 + vec2(0.5/16.0), vec2(0.5/16.0), vec2(15.5/16.0))); }"
                + " vertexUv=uv; }\n");
        int fragment = compile(GL20.GL_FRAGMENT_SHADER, "#version 330 core\n"
                + "uniform sampler2D atlas; uniform int cutout; uniform int hasEnvironment;\n"
                + "uniform vec4 fogColor; uniform float fogEnvironmentalStart; uniform float fogEnvironmentalEnd;"
                + " uniform float fogRenderDistanceStart; uniform float fogRenderDistanceEnd;\n"
                + "in vec4 vertexColor; in vec2 vertexUv; in vec3 relativePosition; out vec4 outColor;\n"
                + "float linearFog(float distance, float start, float end){ if(distance<=start)return 0.0; if(distance>=end)return 1.0; return (distance-start)/(end-start); }\n"
                // Keep the vanilla terrain sampler's texel-centering rule. Plain texture() is
                // observably different at oblique/distant terrain and breaks the image oracle.
                + "vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize){"
                + " vec2 du=dFdx(uv); vec2 dv=dFdy(uv);"
                + " vec2 texelScreenSize=sqrt(du*du+dv*dv);"
                + " vec2 uvTexelCoords=uv/pixelSize;"
                + " vec2 texelCenter=round(uvTexelCoords)-0.5;"
                + " vec2 texelOffset=uvTexelCoords-texelCenter;"
                + " texelOffset=(texelOffset-0.5)*pixelSize/texelScreenSize+0.5;"
                + " texelOffset=clamp(texelOffset,0.0,1.0);"
                + " uv=(texelCenter+texelOffset)*pixelSize;"
                + " return textureGrad(source,uv,du,dv); }\n"
                + "void main(){ vec2 atlasUv=vec2(vertexUv.x,1.0-vertexUv.y);"
                + " vec4 tex=sampleNearest(atlas,atlasUv,1.0/vec2(textureSize(atlas,0)));"
                + " vec4 value=tex*vertexColor; if(cutout!=0 && value.a<0.5) discard;"
                + " if(value.a<=0.0) discard;"
                + " if(hasEnvironment!=0){ float spherical=length(relativePosition); float cylindrical=max(length(relativePosition.xz),abs(relativePosition.y));"
                + " float fog=max(linearFog(spherical,fogEnvironmentalStart,fogEnvironmentalEnd),linearFog(cylindrical,fogRenderDistanceStart,fogRenderDistanceEnd));"
                + " value=vec4(mix(value.rgb,fogColor.rgb,fog*fogColor.a),value.a); }"
                // The vanilla mainRenderTarget is an opaque world-layer color attachment. Once
                // a cutout fragment survives discard, its destination alpha is render-target
                // coverage, not source-atlas alpha. Retaining source alpha makes the G1 oracle
                // compare a material intermediate instead of the authoritative world result.
                + " outColor=vec4(value.rgb,1.0); }\n");
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vertex);
        GL20.glAttachShader(program, fragment);
        GL20.glLinkProgram(program);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteShader(vertex);
            GL20.glDeleteShader(fragment);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("OpenGL replay program link failed: " + log);
        }
        GL20.glDeleteShader(vertex);
        GL20.glDeleteShader(fragment);
        return program;
    }

    private static int compile(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("OpenGL replay shader compilation failed: " + log);
        }
        return shader;
    }

    private static void writePng(Path path, ByteBuffer pixels, int width, int height) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        if (parent != null) Files.createDirectories(parent);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            int sourceY = height - 1 - y;
            for (int x = 0; x < width; x++) {
                int offset = (sourceY * width + x) * 4;
                int r = Byte.toUnsignedInt(pixels.get(offset));
                int g = Byte.toUnsignedInt(pixels.get(offset + 1));
                int b = Byte.toUnsignedInt(pixels.get(offset + 2));
                int a = Byte.toUnsignedInt(pixels.get(offset + 3));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        Path temporary = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
        try {
            if (!ImageIO.write(image, "png", temporary.toFile())) {
                throw new IOException("no PNG writer available");
            }
            Files.move(temporary, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static long fingerprint(ByteBuffer pixels) {
        long hash = 0xCBF29CE484222325L;
        for (int i = 0; i < pixels.limit(); i++) {
            hash ^= Byte.toUnsignedInt(pixels.get(i));
            hash *= 0x100000001B3L;
        }
        return hash;
    }

    private static long totalVertices(RtRenderIr ir) {
        long total = 0L;
        for (RtRenderIrSection section : ir.sections()) total += section.vertexCount();
        return total;
    }

    private record Options(
            Path irPath,
            Path atlasPath,
            Path environmentPath,
            Path outputPath,
            Path vanillaPath,
            int width,
            int height,
            float backgroundR,
            float backgroundG,
            float backgroundB
    ) {
        private static Options parse(String[] args) {
            Map<String, String> values = new HashMap<>();
            for (int i = 0; i < args.length; i++) {
                String key = args[i];
                if (!key.startsWith("--") || i + 1 >= args.length) {
                    throw new IllegalArgumentException("expected --key value arguments");
                }
                values.put(key.substring(2), args[++i]);
            }
            Path ir = requiredPath(values, "ir");
            Path atlas = requiredPath(values, "atlas");
            Path output = requiredPath(values, "output");
            Path environment = values.containsKey("environment")
                    ? Path.of(values.get("environment")).toAbsolutePath().normalize()
                    : Path.of(ir.toString() + ".env");
            Path vanilla = values.containsKey("vanilla") ? Path.of(values.get("vanilla")) : null;
            int width = positiveInt(values.getOrDefault("width", Integer.toString(DEFAULT_WIDTH)), "width");
            int height = positiveInt(values.getOrDefault("height", Integer.toString(DEFAULT_HEIGHT)), "height");
            long pixels = (long) width * height;
            if (pixels > MAX_PIXELS) throw new IllegalArgumentException("output dimensions exceed pixel bound");
            float[] background = parseBackground(values.getOrDefault("background", "0,0,0"));
            return new Options(ir, atlas, environment, output, vanilla, width, height,
                    background[0], background[1], background[2]);
        }

        private static Path requiredPath(Map<String, String> values, String name) {
            String value = values.get(name);
            if (value == null || value.isBlank()) throw new IllegalArgumentException("missing --" + name);
            return Path.of(value).toAbsolutePath().normalize();
        }

        private static int positiveInt(String value, String name) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed <= 0) throw new NumberFormatException();
                return parsed;
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("invalid --" + name + " value");
            }
        }

        private static float[] parseBackground(String value) {
            String[] parts = value.split(",", -1);
            if (parts.length != 3) throw new IllegalArgumentException("background must be r,g,b");
            float[] result = new float[3];
            for (int i = 0; i < 3; i++) {
                try {
                    result[i] = Float.parseFloat(parts[i]);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("background contains a non-number");
                }
                if (!Float.isFinite(result[i]) || result[i] < 0.0F || result[i] > 1.0F) {
                    throw new IllegalArgumentException("background component outside [0,1]");
                }
            }
            return result;
        }
    }

    private static final class Atlas {
        private final int texture;

        private Atlas(int texture) {
            this.texture = texture;
        }

        private static Atlas load(Path path) throws IOException {
            if (!Files.isRegularFile(path)) throw new IOException("atlas file is missing: " + path);
            BufferedImage image = ImageIO.read(path.toFile());
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0
                    || image.getWidth() > 4096 || image.getHeight() > 4096) {
                throw new IOException("atlas image is invalid or exceeds bounds: " + path);
            }
            int texture = GL11.glGenTextures();
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
                uploadLevel(image, 0);
                int mipLevels = 1;
                for (int level = 1; level < 16; level++) {
                    Path mipPath = mipPath(path, level);
                    if (mipPath == null || !Files.isRegularFile(mipPath)) break;
                    BufferedImage mip = ImageIO.read(mipPath.toFile());
                    int expectedWidth = Math.max(1, image.getWidth() >> level);
                    int expectedHeight = Math.max(1, image.getHeight() >> level);
                    if (mip == null || mip.getWidth() != expectedWidth
                            || mip.getHeight() != expectedHeight) {
                        throw new IOException("atlas mip dimensions diverged at level " + level
                                + ": " + mipPath);
                    }
                    uploadLevel(mip, level);
                    mipLevels++;
                }
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                        mipLevels == 1 ? GL11.GL_NEAREST : GL11.GL_NEAREST_MIPMAP_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, mipLevels - 1);
                return new Atlas(texture);
            } catch (IOException | RuntimeException failure) {
                GL11.glDeleteTextures(texture);
                throw failure;
            }
        }

        private static void uploadLevel(BufferedImage image, int level) {
            ByteBuffer pixels = BufferUtils.createByteBuffer(image.getWidth() * image.getHeight() * 4);
            for (int y = image.getHeight() - 1; y >= 0; y--) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int argb = image.getRGB(x, y);
                    pixels.put((byte) (argb >>> 16));
                    pixels.put((byte) (argb >>> 8));
                    pixels.put((byte) argb);
                    pixels.put((byte) (argb >>> 24));
                }
            }
            pixels.flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, level, GL11.GL_RGBA8, image.getWidth(),
                    image.getHeight(), 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        }

        private static Path mipPath(Path base, int level) {
            String name = base.getFileName().toString();
            String suffix = "_0.png";
            if (!name.endsWith(suffix)) return null;
            return base.resolveSibling(name.substring(0, name.length() - suffix.length())
                    + "_" + level + ".png");
        }

        private int texture() {
            return texture;
        }
    }
}
