package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.bridge.AtmosphericMedium;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

@Tag("native")
class AtmosphericFogShaderTest {
    private static long window;
    private static final float SOURCE = .21404114f; // display gray .5
    private static final float EXTINCTION = (float)(Math.log(2) / 50);

    @BeforeAll static void context() {
        assertTrue(glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(1, 1, "Atmospheric fog shader test", 0, 0);
        assertNotEquals(0, window);
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glBindVertexArray(glGenVertexArrays());
        int framebuffer = glGenFramebuffers(), texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 1, 1, 0, GL_RGBA, GL_FLOAT, (ByteBuffer)null);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        glViewport(0, 0, 1, 1);
        int white = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, white);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, new int[]{-1});
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    }

    @AfterAll static void close() {
        GL.setCapabilities(null);
        glfwDestroyWindow(window);
        glfwTerminate();
    }

    @Test void actualTerrainCallCombinesLinearAirWithDisplaySpaceRenderEdge() {
        double throughAir = 1.055 * Math.pow((SOURCE + 1) * .5, 1 / 2.4) - .055;
        assertPixel("terrain", 50, 0, EXTINCTION, throughAir, 1);
        assertPixel("terrain", 50, 50, EXTINCTION, (throughAir + .5) * .5, 1);
        assertPixel("terrain", 200, 60, EXTINCTION, .5, 1);
        assertPixel("terrain", 0, 0, EXTINCTION, 1, 1);
    }

    @Test void vanillaSkyCloudsAndVisibilityOnlyCallsKeepTheirConventions() {
        assertPixel("sky", 50, 0, EXTINCTION, .75, 1); // sky uses 0..FogSkyEnd, equal edge endpoints
        assertPixel("rendertype_clouds", 50, 0, EXTINCTION, 1, .75); // clouds fade alpha only
        assertPixel("glint", 50, 50, EXTINCTION, .25, 1);
    }

    @Test void underwaterStatusAndFallbackUseOriginalCameraRangeAndDisplayColor() {
        assertPixel("particle", 50, 0, -EXTINCTION, .875, 1);
        assertPixel("particle", 50, 0, 0, .875, 1);
        assertPixel("particle", 50, 50, 0, .75, 1);
    }

    @Test void terrainShadowLeavesScatteredAirAndDisplayEdgeVisibleOverBlackSurface() {
        double scatter = 1.055 * Math.pow(.5 * SOURCE, 1 / 2.4) - .055;
        assertPixel("terrain_shadow", 50, 50, EXTINCTION, (scatter + .5) * .5, 1);
    }

    @Test void resolvedDielectricAppliesOnlyInterfaceFadeToNativeTransport() {
        double display = 1.055 * Math.pow(.04, 1 / 2.4) - .055;
        assertPixel("dielectric_composite", 50, 50, EXTINCTION, (display + .5) * .5, 1);
        assertPixel("dielectric_composite", 50, 50, -EXTINCTION, (display + .5) * .5, 1);
    }

    @Test void glassCompositionPreservesNativeColourWithoutAnAirCorrection() {
        var tests=new float[][]{{.01f,.02f,.08f},{.02f,.041f,.16f},{0,0,0}};
        for(boolean water:new boolean[]{false,true})for(var linear:tests){
            var expected=new float[]{0,0,0,1};
            for(int i=0;i<3;i++)expected[i]=(float)(linear[i]<=.0031308 ? 12.92*linear[i] : 1.055*Math.pow(linear[i],1./2.4)-.055);
            assertArrayEquals(expected,renderPixel("dielectric_composite",1,1,EXTINCTION,linear,true,water),2e-5f);
        }
    }

    @Test void darkGlassRetainsTracedRatiosAndShadowDetailWithoutLiftingWater() {
        float previous=0;
        for(float peak:new float[]{.00045f,.001f,.002f,.01f,.04f,.079f,.08f}){
            float[] light={peak,peak*.25f,0};
            float[] pixel=renderPixel("dielectric_composite",1,1,EXTINCTION,light,true,false);
            float[] water=renderPixel("dielectric_composite",1,1,EXTINCTION,light,true,true);
            assertTrue(pixel[0]>previous);
            assertTrue(pixel[0]>=water[0]-2e-5f);
            if(peak<.003f)assertTrue(pixel[0]>water[0]+.08f);
            assertEquals(peak,decode(water[0]),2e-5);
            assertEquals(decode(pixel[0])*.25,decode(pixel[1]),2e-5);
            assertEquals(0,pixel[2]);
            previous=pixel[0];
        }
    }

    @Test void underwaterInterfaceCompressesOnlyBrightHighlightsAndPreservesHue() {
        for (float peak : new float[]{.25f, .72f, 1.2f, 3f, 8f}) {
            float[] light={peak,peak*.4f,peak*.1f};
            var pixel=renderPixel("dielectric_composite",1,1,EXTINCTION,light,false,true);
            float mapped=peak<=.72f?peak:.72f+.15f*(1f-(float)Math.exp(-(peak-.72f)/.70f));
            assertEquals(mapped,decode(pixel[0]),3e-5, "red highlight");
            assertEquals(mapped*.4,decode(pixel[1]),3e-5, "green chroma");
            assertEquals(mapped*.1,decode(pixel[2]),3e-5, "blue chroma");
        }
    }

    private static double decode(float c) {
        return c<=.04045 ? c/12.92 : Math.pow((c+.055)/1.055,2.4);
    }

    private static String shaderResource(String name) {
        try (var in = AtmosphericFogShaderTest.class.getResourceAsStream("/assets/mcvulkanrt/shaders/core/" + name)) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void assertPixel(String name, float sphere, float cylinder, float sigma, double rgb, double alpha) {
        assertPixel(name,sphere,cylinder,sigma,new float[]{.04f,.04f,.04f},false,false,
                new float[]{(float)rgb,(float)rgb,(float)rgb,(float)alpha});
    }

    private static void assertPixel(String name, float sphere, float cylinder, float sigma, float[] transport,
            boolean glassAir, boolean water, float[] expected) {
        assertArrayEquals(expected,renderPixel(name,sphere,cylinder,sigma,transport,glassAir,water),2e-5f,name);
    }

    private static float[] renderPixel(String name, float sphere, float cylinder, float sigma, float[] transport,
            boolean glassAir, boolean water) {
        boolean shadow = name.equals("terrain_shadow"), dielectric = name.equals("dielectric_composite");
        String fragment = WorldShaderFixture.expand(shadow || dielectric ? shaderResource(name+".fsh") : WorldShaderFixture.resource("core/" + name + ".fsh"));
        if(glassAir)fragment=fragment.replace("#version 330","#version 330\n#define GLASS_AIR")
                .replace("#moj_import <mcvulkanrt:bounce_field.glsl>",shaderResource("bounce_field.glsl"))
                .replace("#moj_import <mcvulkanrt:irradiance_field.glsl>",shaderResource("irradiance_field.glsl"));
        String vertex = """
                #version 330
                uniform vec2 distances; uniform int water;
                out float sphericalVertexDistance; out float cylindricalVertexDistance; out float vertexDistance;
                out vec2 texCoord0; out vec4 vertexColor;
                out vec2 texCoord; out vec3 viewPosition; flat out int waterSurface;
                void main() {
                    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
                    texCoord0 = p; vertexColor = vec4(1);
                    texCoord = p; viewPosition = vec3(2.0 * p - 1.0, distances.x); waterSurface = water;
                    sphericalVertexDistance = vertexDistance = distances.x; cylindricalVertexDistance = distances.y;
                }
                """;
        int program = glCreateProgram();
        for (var stage : new int[]{GL_VERTEX_SHADER, GL_FRAGMENT_SHADER}) {
            int shader = glCreateShader(stage);
            glShaderSource(shader, stage == GL_VERTEX_SHADER ? vertex : fragment);
            glCompileShader(shader);
            assertEquals(GL_TRUE, glGetShaderi(shader, GL_COMPILE_STATUS), glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
            glDeleteShader(shader);
        }
        glLinkProgram(program);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
        glUseProgram(program);
        glUniform2f(glGetUniformLocation(program, "distances"), sphere, cylinder);
        glUniform1i(glGetUniformLocation(program,"water"),water?1:0);
        var fog = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
        for (float value : new float[]{.5f,.5f,.5f,1,0,200,40,60,100,200}) fog.putFloat(value);
        AtmosphericMedium.writeUniform(fog, sigma == 0 ? null : new AtmosphericMedium(Math.abs(sigma), SOURCE, SOURCE, SOURCE, sigma < 0));
        int block = glGetUniformBlockIndex(program, "Fog");
        assertEquals(64, glGetActiveUniformBlocki(program, block, GL_UNIFORM_BLOCK_DATA_SIZE));
        var chunk = ByteBuffer.allocateDirect(112).order(ByteOrder.nativeOrder());
        chunk.putFloat(64, 1).putInt(72, 1).putInt(76, 1);
        var dynamic = ByteBuffer.allocateDirect(160).order(ByteOrder.nativeOrder());
        for (int offset = 64; offset < 80; offset += 4) dynamic.putFloat(offset, 1);
        var globals = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).putFloat(40, 1);
        var optical = ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder());
        var interfaceFrame = ByteBuffer.allocateDirect(208).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            optical.putFloat(20*i, 1).putFloat(64+20*i, 1);
            interfaceFrame.putFloat(64+20*i, 1).putFloat(128+20*i, 1);
        }
        optical.putFloat(40, sphere);
        interfaceFrame.putFloat(192, 1).putFloat(196, 1).putFloat(204,glassAir?1:0);
        int[] buffers = {bind(program, "Fog", 0, fog.flip()), bind(program, "ChunkSection", 1, chunk),
                bind(program, "DynamicTransforms", 2, dynamic), bind(program, "Globals", 3, globals),
                bind(program, "OpticalFrame", 4, optical), bind(program, "DielectricFrame", 5, interfaceFrame)};
        int[] textures = {};
        int fieldBuffer=0;
        if (shadow) {
            float raster = (float)((1.055 * Math.pow(.5 * (SOURCE + 1), 1 / 2.4) - .055 + .5) * .5);
            textures = new int[]{texture(program, "InSampler", 1, 0, 1), texture(program, "NativeSampler", 2, raster, 1)};
        } else if (dielectric) {
            textures = new int[]{texture(program,"DielectricSampler",1,new float[]{transport[0],transport[1],transport[2],sphere})};
            if(glassAir){
                textures=new int[]{textures[0],texture(program,"SceneSampler",3,new float[4])};
                var field=ByteBuffer.allocateDirect(48+(75+32+1)*16).order(ByteOrder.nativeOrder());
                fieldBuffer=bind(program,"BounceFrame",6,field);
            }
        }
        glClearColor(-1, -1, -1, -1);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        float[] pixel = new float[4];
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_FLOAT, pixel);
        assertEquals(GL_NO_ERROR, glGetError(), name);
        glDeleteBuffers(buffers);
        if(fieldBuffer!=0)glDeleteBuffers(fieldBuffer);
        glDeleteTextures(textures);
        glActiveTexture(GL_TEXTURE0);
        glDeleteProgram(program);
        return pixel;
    }

    private static int texture(int program, String name, int unit, float rgb, float alpha) {
        return texture(program,name,unit,new float[]{rgb,rgb,rgb,alpha});
    }
    private static int texture(int program,String name,int unit,float[] value) {
        glActiveTexture(GL_TEXTURE0 + unit);
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 1, 1, 0, GL_RGBA, GL_FLOAT,value);
        glUniform1i(glGetUniformLocation(program, name), unit);
        return texture;
    }

    private static int bind(int program, String name, int binding, ByteBuffer bytes) {
        int index = glGetUniformBlockIndex(program, name);
        if (index == GL_INVALID_INDEX) return 0;
        int buffer = glGenBuffers();
        glBindBuffer(GL_UNIFORM_BUFFER, buffer);
        glBufferData(GL_UNIFORM_BUFFER, bytes, GL_STREAM_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER, binding, buffer);
        glUniformBlockBinding(program, index, binding);
        return buffer;
    }
}
