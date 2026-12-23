package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL33.*;

@Tag("native")
class ShadowReconstructionGpuTest {
    private static String source(String name)throws Exception {
        try(var input=ShadowReconstructionGpuTest.class.getClassLoader().getResourceAsStream("assets/mcvulkanrt/shaders/core/"+name)) {
            assertNotNull(input);return new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
    private static int program(String source) {
        int vertex=glCreateShader(GL_VERTEX_SHADER),fragment=glCreateShader(GL_FRAGMENT_SHADER);
        glShaderSource(vertex,"#version 330\nout vec2 texCoord;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);texCoord=p;gl_Position=vec4(p*2-1,0,1);}");
        glShaderSource(fragment,WorldShaderFixture.expand(source));glCompileShader(vertex);glCompileShader(fragment);
        assertEquals(GL_TRUE,glGetShaderi(vertex,GL_COMPILE_STATUS),glGetShaderInfoLog(vertex));
        assertEquals(GL_TRUE,glGetShaderi(fragment,GL_COMPILE_STATUS),glGetShaderInfoLog(fragment));
        int p=glCreateProgram();glAttachShader(p,vertex);glAttachShader(p,fragment);glLinkProgram(p);
        assertEquals(GL_TRUE,glGetProgrami(p,GL_LINK_STATUS),glGetProgramInfoLog(p));glDeleteShader(vertex);glDeleteShader(fragment);
        WorldShaderFixture.bindNeutralFog(p);
        glUseProgram(p);String[] names={"InSampler","DepthSampler","NativeSampler","ReconstructionSampler"};
        for(int unit=0;unit<names.length;unit++)glUniform1i(glGetUniformLocation(p,names[unit]),unit);
        // Match ShadowPresenter's no-atlas binding; unit 0 is the coarse gain, not a pointer table.
        glUniform1i(glGetUniformLocation(p,"DirectRefinementSampler"),1);
        return p;
    }
    private static int texture(int width,int height,int format,int channels,int type,Buffer pixels) {
        int texture=glGenTextures();glBindTexture(GL_TEXTURE_2D,texture);
        if(pixels instanceof FloatBuffer floats)glTexImage2D(GL_TEXTURE_2D,0,format,width,height,0,channels,type,floats);
        else glTexImage2D(GL_TEXTURE_2D,0,format,width,height,0,channels,type,(ByteBuffer)pixels);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);return texture;
    }
    private static void bind(int unit,int texture){glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,texture);}
    @Test void reliefAtlasUsesDisplayCentresAndRejectsForeignHits() throws Exception {
        assertTrue(ShadowSampling.canRefineDirect(640,374,2560,1494));
        assertFalse(ShadowSampling.canRefineDirect(2560,1494,2560,1494));
        assertFalse(ShadowSampling.canRefineDirect(640,373,2560,1494));
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(32,30,"Display-centre direct refinement",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        try {
            int pipeline=program(source("terrain_shadow.fsh").replace("#version 330","#version 330\n#define FLOAT_GAIN 1"));
            glUseProgram(pipeline);glUniform1i(glGetUniformLocation(pipeline,"DirectRefinementSampler"),4);
            float[] matrices=new float[52];for(int i=0;i<4;i++)matrices[5*i]=1;
            int buffer=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,buffer);glBufferData(GL_UNIFORM_BUFFER,matrices,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,2,buffer);glUniformBlockBinding(pipeline,glGetUniformBlockIndex(pipeline,"OpticalFrame"),2);
            // Grid row 3 begins at display row 11, not 12. The second site sees a foreign receiver.
            var atlas=ByteBuffer.allocateDirect(8*8*16).order(ByteOrder.nativeOrder()).asFloatBuffer();
            atlas.put(3*8+2,1);atlas.position(16*4);
            float distance=(float)Math.sqrt(.5*.5+Math.pow(17./32-1,2)+Math.pow(1-23./30,2));
            atlas.put(.294f).put(.4f).put(.5f).put(distance).put(.294f).put(.4f).put(.5f).put(distance+2);atlas.rewind();
            int detail=texture(8,8,GL_RGBA32F,GL_RGBA,GL_FLOAT,atlas);
            var depths=ByteBuffer.allocateDirect(32*30*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            var white=ByteBuffer.allocateDirect(32*30*4);
            for(int i=0;i<32*30;i++){depths.put(.5f);white.putInt(-1);}depths.flip();white.flip();
            int depth=texture(32,30,GL_R32F,GL_RED,GL_FLOAT,depths),nativeColor=texture(32,30,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white);
            int mask=texture(8,8,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white),target=texture(32,30,GL_RGBA32F,GL_RGBA,GL_FLOAT,null);
            glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
            bind(0,mask);bind(1,depth);bind(2,nativeColor);bind(4,detail);glViewport(0,0,32,30);glDrawArrays(GL_TRIANGLES,0,3);
            float[] result=new float[32*30*4];glReadPixels(0,0,32,30,GL_RGBA,GL_FLOAT,result);
            assertEquals(GL_NO_ERROR,glGetError());
            for(int i=0;i<32*30;i++)assertEquals(i==18*32+8?.294:1,result[i*4],1e-5,"display pixel "+i);
        } finally {GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }
    @Test void mappedNormalCannotTiltVerifiedRasterPlaneOrBorrowAcrossSilhouette() throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        long window=GLFW.glfwCreateWindow(8,4,"Receiver plane",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        try {
            String shader=source("optical_receiver.fsh")
                    .replace("#moj_import <mcvulkanrt:receiver_geometry.glsl>",source("receiver_geometry.glsl"))
                    .replace("#moj_import <mcvulkanrt:receiver_plane.glsl>",source("receiver_plane.glsl"));
            int pipeline=program(shader);glUseProgram(pipeline);
            String[] samplers={"ReceiverDistanceSampler","ReceiverMotionSampler","DepthSampler"};
            for(int i=0;i<3;i++)glUniform1i(glGetUniformLocation(pipeline,samplers[i]),i);
            float[] matrices=new float[32];for(int i=0;i<2;i++)for(int j=0;j<4;j++)matrices[i*16+j*5]=1;
            int buffer=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,buffer);glBufferData(GL_UNIFORM_BUFFER,matrices,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,0,buffer);glUniformBlockBinding(pipeline,glGetUniformBlockIndex(pipeline,"OpticalFrame"),0);
            // With identity view-from-clip the two rays hit z=.5 at x=+/- .25.
            FloatBuffer hit=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int i=0;i<2;i++)hit.put(.6f).put(0).put(.8f).put((float)Math.sqrt(.3125));hit.flip();
            FloatBuffer geometry=ByteBuffer.allocateDirect(8*4*8).order(ByteOrder.nativeOrder()).asFloatBuffer();
            FloatBuffer depths=ByteBuffer.allocateDirect(8*4*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            // RG16F: zero wind, opaque Z face (axis 3) with full support. Only depth differs.
            int zFace=(3<<8)|255;
            for(int i=0;i<32;i++){geometry.put(0).put(zFace);depths.put(i%8<4?.5f:.75f);}geometry.flip();depths.flip();
            int distances=texture(2,1,GL_RGBA32F,GL_RGBA,GL_FLOAT,hit),motion=texture(8,4,GL_RG16F,GL_RG,GL_FLOAT,geometry);
            int depth=texture(8,4,GL_R32F,GL_RED,GL_FLOAT,depths),target=texture(2,1,GL_RGBA32F,GL_RGBA,GL_FLOAT,null);
            glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
            bind(0,distances);bind(1,motion);bind(2,depth);glViewport(0,0,2,1);glDrawArrays(GL_TRIANGLES,0,3);
            float[] result=new float[8];glReadPixels(0,0,2,1,GL_RGBA,GL_FLOAT,result);
            assertEquals(GL_NO_ERROR,glGetError());
            // xyz are affine depth coefficients, w is depth evaluated at the coarse NDC centre.
            // At right the RT plane through (.25,0,.5) is z=.6875-.75*x, evaluated at x=.5.
            assertArrayEquals(new float[]{0,0,.5f,.5f, -.75f,0,.6875f,.3125f},result,1.e-5f,
                    "Only the depth-matched left receiver may replace the mapped RT normal");
        } finally {GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();}
    }
    private static double area(double d,double a,double b) {
        if(Math.min(a,b)<1e-8)return Math.clamp(.5+d/Math.max(a,b),0,1);
        double z=Math.clamp(d+(a+b)*.5,0,a+b),x=Math.max(0,z-a),y=Math.max(0,z-b),q=Math.max(0,z-a-b);
        return Math.clamp((z*z-x*x-y*y+q*q)/(2*a*b),0,1);
    }
    private static void image(Path path,byte[] data,int w,int h)throws Exception {
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){int p=(y*w+x)*4;image.setRGB(x,h-1-y,(data[p]&255)<<16|(data[p+1]&255)<<8|data[p+2]&255);}
        ImageIO.write(image,"png",path.toFile());
    }
    @Test void reconstructedShadowRangeDoesNotBorrowAcrossCubeFaceDepthEdges()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(8,4,"Hidden cube-edge reconstruction regression",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int composite=0,legacyComposite=0,vao=0,fbo=0;
        int mask=0,depth=0,nativeColor=0,reconstruction=0,target=0;
        try {
            String compositeSource=source("terrain_shadow.fsh").replace("#version 330","#version 330\n#define SHADOW_RECONSTRUCTION 1");
            String legacySource=compositeSource.replace("if(difference<.03){low=min(low,factor);high=max(high,factor);}","low=min(low,factor);high=max(high,factor);");
            assertNotEquals(compositeSource,legacySource,"Regression must compare against the former cross-depth range behavior");
            legacyComposite=program(legacySource);composite=program(compositeSource);
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            var maskPixels=ByteBuffer.allocateDirect(4*4*4);
            for(int y=0;y<4;y++)for(int x=0;x<4;x++){
                byte gain=(byte)(x==0?51:128);
                maskPixels.put(gain).put(gain).put(gain).put((byte)255);
            }maskPixels.flip();
            mask=texture(4,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,maskPixels);
            var depthPixels=ByteBuffer.allocateDirect(8*4*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int y=0;y<4;y++)for(int x=0;x<8;x++)depthPixels.put(x<3?.5f:.8f);
            depthPixels.flip();depth=texture(8,4,GL_R32F,GL_RED,GL_FLOAT,depthPixels);
            var nativePixels=ByteBuffer.allocateDirect(8*4*4);
            for(int i=0;i<8*4;i++)nativePixels.put((byte)120).put((byte)120).put((byte)120).put((byte)255);
            nativePixels.flip();nativeColor=texture(8,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,nativePixels);
            var reconstructionPixels=ByteBuffer.allocateDirect(4*4*4*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int i=0;i<4*4;i++)reconstructionPixels.put(1f).put(0f).put(-.75f).put(1f);
            reconstructionPixels.flip();reconstruction=texture(4,4,GL_RGBA16F,GL_RGBA,GL_FLOAT,reconstructionPixels);
            target=texture(8,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
            assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
            glViewport(0,0,8,4);bind(0,mask);bind(1,depth);bind(2,nativeColor);bind(3,reconstruction);
            var output=ByteBuffer.allocateDirect(8*4*4);
            glUseProgram(legacyComposite);glDrawArrays(GL_TRIANGLES,0,3);glReadPixels(0,0,8,4,GL_RGBA,GL_UNSIGNED_BYTE,output);
            int legacyShadedFacePixel=Byte.toUnsignedInt(output.get((1*8+2)*4));
            output.clear();glUseProgram(composite);glDrawArrays(GL_TRIANGLES,0,3);glReadPixels(0,0,8,4,GL_RGBA,GL_UNSIGNED_BYTE,output);
            int shadedFacePixel=Byte.toUnsignedInt(output.get((1*8+2)*4));
            assertTrue(legacyShadedFacePixel>75,"Legacy reconstruction must reproduce adjacent-face brightening; red="+legacyShadedFacePixel);
            assertTrue(shadedFacePixel<=60,"Depth-aware reconstruction must preserve the shaded face; red="+shadedFacePixel);
            System.out.println("CUBE_EDGE_SHADOW_RECONSTRUCTION legacyRed="+legacyShadedFacePixel+" fixedRed="+shadedFacePixel);
            assertEquals(GL_NO_ERROR,glGetError());
        } finally {
            if(target!=0)glDeleteTextures(target);if(reconstruction!=0)glDeleteTextures(reconstruction);
            if(nativeColor!=0)glDeleteTextures(nativeColor);if(depth!=0)glDeleteTextures(depth);if(mask!=0)glDeleteTextures(mask);
            if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(legacyComposite!=0)glDeleteProgram(legacyComposite);if(composite!=0)glDeleteProgram(composite);
            GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    @Test void integratedCoverageAvoidsDoubleBlurWithoutChangingUnresolvedOrOpaqueSamples()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden integrated coverage comparison",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int oldPrepass=0,newPrepass=0,composite=0,vao=0,fbo=0;
        Path output=Path.of("build/leaf-antialias/far-edge-gpu");Files.createDirectories(output);
        try {
            String frozen;
            try(var input=getClass().getClassLoader().getResourceAsStream("assets/mcvulkanrt/reference/shadow-r4/shadow_reconstruct.fsh")) {
                assertNotNull(input);frozen=new String(input.readAllBytes(),StandardCharsets.UTF_8);
            }
            oldPrepass=program(frozen);newPrepass=program(source("shadow_reconstruct.fsh"));
            composite=program(source("terrain_shadow.fsh").replace("#version 330","#version 330\n#define SHADOW_RECONSTRUCTION 1"));
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            double[] error=new double[2],motionError=new double[2];long pixels=0,motionPixels=0,exactPixels=0;int cases=0;
            for(int scale:new int[]{3,4}) {
                int w=240,h=192,mw=w/scale,mh=h/scale;
                var white=ByteBuffer.allocateDirect(w*h*4);var depthData=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
                for(int i=0;i<w*h;i++){white.put((byte)200).put((byte)200).put((byte)200).put((byte)255);depthData.putFloat(.5f);}white.flip();depthData.flip();
                int nativeColor=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white),depth=texture(w,h,GL_R32F,GL_RED,GL_FLOAT,depthData);
                int mask=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null),aux=texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);
                int target=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                try {
                    for(int marker:new int[]{64,0,255})for(double slope:new double[]{.13,.31,.73,1.3}) {
                        byte[][] previous=null;double[] previousTruth=null;
                        for(int phase=0;phase<16;phase++) {
                            double intercept=w*.5-slope*h*.5+phase*.19;byte[][] frames=new byte[2][];
                            for(int mode=0;mode<2;mode++) {
                                var maskData=ByteBuffer.allocateDirect(mw*mh*4);
                                for(int y=0;y<mh;y++)for(int x=0;x<mw;x++) {
                                    double coverage=area((x+.5)*scale-slope*(h-(y+.5)*scale)-intercept,scale,Math.abs(slope)*scale);
                                    if(marker==255)coverage=coverage>.5?1:0;
                                    int value=(int)Math.round(128*(.4+.6*coverage));
                                    int a=marker==64&&mode==0?0:marker;
                                    maskData.put((byte)value).put((byte)value).put((byte)value).put((byte)a);
                                }maskData.flip();bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,maskData);
                                bind(1,depth);bind(2,nativeColor);bind(3,aux);
                                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,aux,0);glViewport(0,0,mw,mh);
                                glUseProgram(mode==0?oldPrepass:newPrepass);glDrawArrays(GL_TRIANGLES,0,3);
                                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);glViewport(0,0,w,h);
                                glUseProgram(composite);glDrawArrays(GL_TRIANGLES,0,3);
                                var data=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,data);
                                frames[mode]=new byte[data.remaining()];data.get(frames[mode]);
                            }
                            if(marker!=64){assertArrayEquals(frames[0],frames[1],"Unresolved/opaque final pixels must not change");exactPixels+=(long)w*h;}
                            else {
                                double[] truth=new double[w*h];byte[] reference=new byte[w*h*4];
                                for(int y=0;y<h;y++)for(int x=0;x<w;x++) {
                                    int i=y*w+x,p=i*4;truth[i]=80+120*area(x+.5-slope*(y+.5)-intercept,1,Math.abs(slope));
                                    reference[p]=reference[p+1]=reference[p+2]=(byte)Math.round(truth[i]);reference[p+3]=(byte)255;
                                    if(x<12||x>=w-12||y<12||y>=h-12)continue;
                                    pixels++;
                                    for(int mode=0;mode<2;mode++) {
                                        error[mode]+=Math.abs((frames[mode][p]&255)-truth[i]);
                                        if(previous!=null) {
                                            double delta=(frames[mode][p]&255)-(previous[mode][p]&255)-(truth[i]-previousTruth[i]);
                                            motionError[mode]+=delta*delta;
                                        }
                                    }
                                    if(previous!=null)motionPixels++;
                                }
                                if(scale==4&&slope==.31&&phase==4){image(output.resolve("before.png"),frames[0],w,h);image(output.resolve("after.png"),frames[1],w,h);image(output.resolve("reference.png"),reference,w,h);}
                                previous=frames;previousTruth=truth;
                            }
                            cases++;
                        }
                    }
                    assertEquals(GL_NO_ERROR,glGetError());
                } finally {glDeleteTextures(nativeColor);glDeleteTextures(depth);glDeleteTextures(mask);glDeleteTextures(aux);glDeleteTextures(target);}
            }
            String report="cases="+cases+" integratedPixels="+pixels+" exactUnresolvedOpaquePixels="+exactPixels
                    +" beforeMeanAbsoluteByteError="+error[0]/pixels+" afterMeanAbsoluteByteError="+error[1]/pixels
                    +" beforeMotionRms="+Math.sqrt(motionError[0]/motionPixels)+" afterMotionRms="+Math.sqrt(motionError[1]/motionPixels);
            Files.writeString(output.resolve("quality.txt"),report+System.lineSeparator(),StandardCharsets.UTF_8);
            System.out.println("INTEGRATED_COVERAGE_DOUBLE_BLUR_GPU_QUALITY "+report);
            assertTrue(error[1]<error[0]*.9,"Must reduce integrated-edge error by at least 10%: "+report);
            assertTrue(motionError[1]<=motionError[0],"Moving-edge error must not regress: "+report);
        } finally {
            if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(oldPrepass!=0)glDeleteProgram(oldPrepass);if(newPrepass!=0)glDeleteProgram(newPrepass);if(composite!=0)glDeleteProgram(composite);
            GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    @Test void straightEdgesImproveAndUnresolvedPatternsAreNotInventedAsLines()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden shadow reconstruction oracle",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int baseline=0,candidate=0,prepass=0,vao=0,fbo=0;
        Path output=Path.of("build/leaf-antialias/gpu-oracle");Files.createDirectories(output);
        try {
            baseline=program(source("terrain_shadow.fsh"));
            candidate=program(source("terrain_shadow.fsh").replace("#version 330","#version 330\n#define SHADOW_RECONSTRUCTION 1"));
            prepass=program(source("shadow_reconstruct.fsh"));
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            double oldError=0,newError=0;long pixels=0;int cases=0;
            double oldMotionError=0,newMotionError=0;long motionPixels=0;
            byte[][] previousFrames=null;byte[] previousReference=null;
            for(int scale:new int[]{2,3,4}) {
                int w=240,h=192,mw=w/scale,mh=h/scale;
                ByteBuffer white=ByteBuffer.allocateDirect(w*h*4),depthData=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
                for(int i=0;i<w*h;i++){white.put((byte)200).put((byte)200).put((byte)200).put((byte)255);depthData.putFloat(.5f);}white.flip();depthData.flip();
                int nativeColor=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white),depth=texture(w,h,GL_R32F,GL_RED,GL_FLOAT,depthData);
                int mask=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null),aux=texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);
                int target=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                try {
                    for(double slope:new double[]{.13,.31,.5,.73,1.3,2.2})for(int phase=0;phase<8;phase++) {
                        double intercept=w*.5-slope*h*.5+phase*.43;
                        byte[][] frames=new byte[2][];
                        for(int mode=0;mode<2;mode++) {
                            var maskData=ByteBuffer.allocateDirect(mw*mh*4);
                            // Both paths receive the same single-point opaque shadow samples.
                            // Extra cutout samples must not inflate the line-reconstruction score.
                            double[][] offsets={{0,0}};
                            for(int y=0;y<mh;y++)for(int x=0;x<mw;x++) {
                                double coverage=0;
                                for(var offset:offsets)if((x+.5+offset[0])*scale-slope*(h-(y+.5+offset[1])*scale)-intercept>0)coverage++;
                                int value=(int)Math.round(128*(.4+.6*coverage/offsets.length));
                                maskData.put((byte)value).put((byte)value).put((byte)value).put((byte)255);
                            }maskData.flip();bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,maskData);
                            bind(1,depth);bind(2,nativeColor);bind(3,aux);
                            if(mode==1) {
                                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,aux,0);
                                glViewport(0,0,mw,mh);glUseProgram(prepass);glDrawArrays(GL_TRIANGLES,0,3);
                            }
                            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
                            glViewport(0,0,w,h);glUseProgram(mode==0?baseline:candidate);glDrawArrays(GL_TRIANGLES,0,3);
                            var data=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,data);
                            frames[mode]=new byte[data.remaining()];data.get(frames[mode]);
                        }
                        byte[] reference=new byte[w*h*4];
                        for(int y=0;y<h;y++)for(int x=0;x<w;x++) {
                            double truth=80+120*area(x+.5-slope*(y+.5)-intercept,1,Math.abs(slope));
                            int p=(y*w+x)*4;reference[p]=reference[p+1]=reference[p+2]=(byte)Math.round(truth);reference[p+3]=(byte)255;
                            if(x>=12 && x<w-12 && y>=12 && y<h-12) {
                                oldError+=Math.abs((frames[0][p]&255)-truth);newError+=Math.abs((frames[1][p]&255)-truth);pixels++;
                                if(phase>0) {
                                    double trueDelta=(reference[p]&255)-(previousReference[p]&255);
                                    double oldDelta=(frames[0][p]&255)-(previousFrames[0][p]&255)-trueDelta;
                                    double newDelta=(frames[1][p]&255)-(previousFrames[1][p]&255)-trueDelta;
                                    oldMotionError+=oldDelta*oldDelta;newMotionError+=newDelta*newDelta;motionPixels++;
                                }
                            }
                        }
                        previousFrames=frames;previousReference=reference;
                        if(scale==4 && slope==.31 && phase==3) {
                            image(output.resolve("baseline.png"),frames[0],w,h);image(output.resolve("candidate.png"),frames[1],w,h);image(output.resolve("reference.png"),reference,w,h);
                        }
                        cases++;
                    }
                    // Four or more alternating crossings cannot be represented by one fitted line.
                    var checker=ByteBuffer.allocateDirect(mw*mh*4);
                    for(int y=0;y<mh;y++)for(int x=0;x<mw;x++){byte c=(byte)(((x+y)&1)==0?128:51);checker.put(c).put(c).put(c).put((byte)0);}checker.flip();
                    bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,checker);bind(1,depth);
                    glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,aux,0);glViewport(0,0,mw,mh);glUseProgram(prepass);glDrawArrays(GL_TRIANGLES,0,3);
                    var info=ByteBuffer.allocateDirect(mw*mh*16).order(ByteOrder.nativeOrder()).asFloatBuffer();glReadPixels(0,0,mw,mh,GL_RGBA,GL_FLOAT,info);
                    for(int y=2;y<mh-2;y++)for(int x=2;x<mw-2;x++)assertEquals(0f,info.get((y*mw+x)*4+3),"Unresolved checkerboard must not become a line");
                    // Fine alpha can alias into a perfectly straight-looking coarse
                    // edge. The RT complexity flag must veto fitting even then.
                    checker.clear();
                    for(int y=0;y<mh;y++)for(int x=0;x<mw;x++) {
                        byte c=(byte)(x>mw/2+y/4-mh/8?128:51);
                        checker.put(c).put(c).put(c).put((byte)0);
                    }checker.flip();
                    bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,checker);
                    glDrawArrays(GL_TRIANGLES,0,3);info.clear();glReadPixels(0,0,mw,mh,GL_RGBA,GL_FLOAT,info);
                    for(int y=2;y<mh-2;y++)for(int x=2;x<mw-2;x++)assertEquals(0f,info.get((y*mw+x)*4+3),"Aliased alpha edge must not become an invented line");
                    assertEquals(GL_NO_ERROR,glGetError());
                } finally {glDeleteTextures(nativeColor);glDeleteTextures(depth);glDeleteTextures(mask);glDeleteTextures(aux);glDeleteTextures(target);}
            }
            String report="cases="+cases+" pixels="+pixels+" baselineMeanAbsoluteByteError="+oldError/pixels+" candidateMeanAbsoluteByteError="+newError/pixels
                    +" baselineMotionRmsByteError="+Math.sqrt(oldMotionError/motionPixels)+" candidateMotionRmsByteError="+Math.sqrt(newMotionError/motionPixels);
            Files.writeString(output.resolve("quality.txt"),report+System.lineSeparator(),StandardCharsets.UTF_8);
            System.out.println("SHADOW_RECONSTRUCTION_GPU_QUALITY "+report);
            assertTrue(newError<oldError*.85,"Production reconstruction must improve aggregate straight-edge error by at least 15%: "+report);
            assertTrue(newMotionError<oldMotionError,"Moving-edge error must also improve: "+report);
        } finally {
            if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(baseline!=0)glDeleteProgram(baseline);if(candidate!=0)glDeleteProgram(candidate);if(prepass!=0)glDeleteProgram(prepass);
            GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
}
