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

    @Test void waterDoesNotExtrudeTheLastVisibleTexelAcrossADepthStep() {
        checkWaterRay(WaterCase.DEPTH_STEP);
    }

    @Test void waterRefractionSkipsForegroundDepthAndReachesTheVisibleBed() {
        checkWaterRay(WaterCase.INTERRUPTED);
    }

    @Test void submergedBedBehindAnOpaqueBankKeepsItsOwnLight() {
        checkWaterRay(WaterCase.HIDDEN);
    }

    @Test void walkingCameraDoesNotMoveTheWaterRayOntoTheBankTwice() {
        checkWaterRay(WaterCase.WALKING);
    }

    private enum WaterCase { DEPTH_STEP, INTERRUPTED, HIDDEN, WALKING }
    private static void checkWaterRay(WaterCase scenario) {
        // Exercise the production ray search in isolation. Reversed depth = 1/distance;
        // a tilted water face at z=-2 sends the centre ray towards lower screen rows.
        String fragment=WorldShaderFixture.expand(shaderResource("dielectric_composite.fsh"))
                .replace("#version 330", "#version 330\n#define TRANSMITTED_FILL")
                .replace("#moj_import <mcvulkanrt:bounce_field.glsl>",shaderResource("bounce_field.glsl"))
                .replace("#moj_import <mcvulkanrt:irradiance_field.glsl>",shaderResource("irradiance_field.glsl"))
                .replace("void main()", "void interfaceMain()") + """
                void main(){
                    vec3 n=normalize(vec3(0.,.8660254,.5));
                    fragColor=vec4(transmittedFill(n,n),1.);
                }
                """;
        String vertex="""
                #version 330
                out vec3 viewPosition;
                void main(){
                    vec2 p=vec2((gl_VertexID<<1)&2, gl_VertexID&2);
                    gl_Position=vec4(p*2.-1.,0.,1.);
                    viewPosition=vec3(0.,0.,-2.);
                }
                """;
        int program=link(vertex,fragment);
        var projection=ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder());
        projection.putFloat(0,1).putFloat(20,1).putFloat(44,-1).putFloat(56,1);
        var frame=ByteBuffer.allocateDirect(208).order(ByteOrder.nativeOrder());
        frame.putFloat(64,1).putFloat(84,1).putFloat(108,1).putFloat(120,-1);
        frame.putFloat(192,1).putFloat(196,1);
        var filter=ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        filter.putFloat(0,1).putFloat(4,1).putFloat(8,1).putFloat(12,1.333f);
        var bounce=ByteBuffer.allocateDirect(48+(32+1)*16).order(ByteOrder.nativeOrder());
        if(scenario==WaterCase.HIDDEN){
            frame.putFloat(128,1).putFloat(148,1).putFloat(168,1);
            bounce.putFloat(0,8.5f).putFloat(4,8.5f).putFloat(8,10.5f).putInt(32,1);
            bounce.putFloat(bounce.capacity()-4,1);
        }
        int[] buffers={bind(program,"Projection",0,projection),bind(program,"DielectricFrame",1,frame),
                bind(program,"FilterMaterial",2,filter),bind(program,"BounceFrame",3,bounce)};
        int[] textures={texture(program,"InSampler",1,.5f,1),texture(program,"ReceiverMaterialSampler",2,1,1),
                texture(program,"ReceiverMotionSampler",8,0,0),
                texture(program,"SceneSampler",3,0,1),texture(program,"HistorySampler",5,0,0),
                texture(program,"BedFaceSampler",6,0,0),texture(program,"BedAtlasSampler",7,0,0),texture(program,"DepthSampler",4,0,1)};
        try {
            // Isolate the water-ray test with co-sited light, depth and material
            // evidence. A single arbitrary low-res texel cannot certify a bed.
            int w=scenario==WaterCase.WALKING?65:1,h=scenario==WaterCase.WALKING?1:64;
            float[] fill=new float[w*h*4],geometry=new float[fill.length];
            for(int i=0;i<w*h;i++){
                fill[4*i]=fill[4*i+1]=fill[4*i+2]=.5f;fill[4*i+3]=1;
                geometry[4*i+1]=1023;geometry[4*i+2]=Float.float16ToFloat((short)0x401);
            }
            glActiveTexture(GL_TEXTURE1);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,w,h,0,GL_RGBA,GL_FLOAT,fill);
            glActiveTexture(GL_TEXTURE8);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,w,h,0,GL_RGBA,GL_FLOAT,geometry);
            glActiveTexture(GL_TEXTURE4);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            if(scenario==WaterCase.HIDDEN){
                float[] depth=new float[64];java.util.Arrays.fill(depth,1f/6f);
                java.util.Arrays.fill(depth,0,28,1f);
                glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,1,64,0,GL_RED,GL_FLOAT,depth);
                glActiveTexture(GL_TEXTURE3);
                float[] light=new float[8*8*8*4];java.util.Arrays.fill(light,1);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,8,64,0,GL_RGBA,GL_FLOAT,light);
                glActiveTexture(GL_TEXTURE6);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,64,160,0,GL_RGBA,GL_UNSIGNED_BYTE,new int[64*160]);
                glActiveTexture(GL_TEXTURE5);
                // A green bed behind water; the screen-space foreground is white.
                int[] cells=new int[4096];
                for(int i=0;i<cells.length;i++)cells[i]=(i/16%16<=5)?0x0000ff00:0x41010000;
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,16,256,0,GL_RGBA,GL_UNSIGNED_BYTE,cells);
                float[] pixel=readWaterPixel();
                assertTrue(pixel[1]>.15f && pixel[0]<.02f,"Use the submerged receiver, never the bank");
                // Only uncover the projection of that same bed. The refracted
                // ray has not moved; nearby foreground light must not bleed in.
                glActiveTexture(GL_TEXTURE4);
                java.util.Arrays.fill(depth,1f/4.5f);
                glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,1,64,0,GL_RED,GL_FLOAT,depth);
                assertArrayEquals(pixel,readWaterPixel(),1e-5f,"A projected bank must not outline the bed");
                return;
            }
            if(scenario==WaterCase.INTERRUPTED){
                // Foreground silhouettes cross the projected refracted ray
                // before its submerged bed becomes visible again.
                float[] depth=new float[64];java.util.Arrays.fill(depth,1f/6f);
                java.util.Arrays.fill(depth,25,28,1f);
                glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,1,64,0,GL_RED,GL_FLOAT,depth);
                float[] pixel=readWaterPixel();
                assertEquals(1f,pixel[3]);
                assertTrue(pixel[0]>.15f,"Foreground silhouette must not hide the visible submerged bed");
                return;
            }
            if(scenario==WaterCase.WALKING){
                // CameraFrame has folded the projection translation into the eye.
                // Only the central column is water. Correct rays stay in that
                // column both at entry and at the refracted receiver below it.
                float[] depth=new float[65];
                java.util.Arrays.fill(depth,1f);
                glBindBuffer(GL_UNIFORM_BUFFER,buffers[0]);
                for(float shift:new float[]{0f,-.12f,.12f}){
                    projection.putFloat(48,shift);
                    glBufferSubData(GL_UNIFORM_BUFFER,0,projection);
                    for(boolean blocked:new boolean[]{false,true}){
                        depth[32]=blocked?1f:1f/6;
                        glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,65,1,0,GL_RED,GL_FLOAT,depth);
                        float[] pixel=readWaterPixel();
                        assertEquals(blocked?-1f:1f,pixel[3],"Water coverage at projection shift "+shift);
                        if(!blocked)assertTrue(pixel[0]>.15f,"Refracted ray lost its bed at shift "+shift);
                    }
                }
                return;
            }
            // Flat bed, bank in front of the interface, then a submerged ledge
            // behind the interface but still well ahead of the ray endpoint.
            for(float distance:new float[]{6,1,2.1f}){
                float[] depth=new float[64];
                for(int y=0;y<64;y++)depth[y]=1f/(y<28?distance:6f);
                glTexImage2D(GL_TEXTURE_2D,0,GL_R32F,1,64,0,GL_RED,GL_FLOAT,depth);
                float[] pixel=readWaterPixel();
                assertEquals(1f,pixel[3]);
                if(distance==6)assertTrue(pixel[0]>.15f,"Valid bottom must retain transmitted diffuse light");
                else assertEquals(0f,pixel[0],1e-6f,"False intersection at depth "+distance);
            }
        }finally{
            glDeleteBuffers(buffers);glDeleteTextures(textures);glActiveTexture(GL_TEXTURE0);glDeleteProgram(program);
        }
    }

    private static float[] readWaterPixel(){
        glClearColor(-1,-1,-1,-1);glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] pixel=new float[4];
        glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,pixel);
        assertEquals(GL_NO_ERROR,glGetError());
        return pixel;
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
        int program = link(vertex,fragment);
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
                var field=ByteBuffer.allocateDirect(48+(32+1)*16).order(ByteOrder.nativeOrder());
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

    private static int link(String vertex,String fragment) {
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
        return program;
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
