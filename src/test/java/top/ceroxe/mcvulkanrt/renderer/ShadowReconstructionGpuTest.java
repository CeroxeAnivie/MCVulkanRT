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
    private static String resource(String path)throws Exception {
        try(var input=ShadowReconstructionGpuTest.class.getClassLoader().getResourceAsStream("assets/mcvulkanrt/"+path)) {
            assertNotNull(input,path);
            return new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
    private static String source(String name)throws Exception {
        String text=resource("shaders/core/"+name);
        var imports=java.util.regex.Pattern.compile("(?m)^#moj_import <mcvulkanrt:([a-z_]+\\.glsl)>$").matcher(text);
        var expanded=new StringBuilder();
        while(imports.find())imports.appendReplacement(expanded,java.util.regex.Matcher.quoteReplacement(source(imports.group(1))));
        return imports.appendTail(expanded).toString();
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
        glUseProgram(p);String[] names={"InSampler","DepthSampler","NativeSampler","ReceiverPlaneSampler",
                "DirectRefinementSampler","ReceiverMotionSampler","ReceiverMaterialSampler","PenumbraSampler","IndirectSampler"};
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
    private static int composite(boolean hdr,boolean contours)throws Exception {
        int p=program(source("terrain_shadow.fsh").replace("#version 330","#version 450\n#define OPTICAL_DIFFUSE 1\n#define FLOAT_GAIN "+(hdr?1:0)+"\n#define SUN_PENUMBRA "+(contours?1:0)));
        float[] frame=new float[56];
        for(int m=0;m<3;m++)for(int i=0;i<4;i++)frame[16*m+5*i]=1;
        int buffer=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,buffer);glBufferData(GL_UNIFORM_BUFFER,frame,GL_STATIC_DRAW);
        glBindBufferBase(GL_UNIFORM_BUFFER,2,buffer);glUniformBlockBinding(p,glGetUniformBlockIndex(p,"OpticalFrame"),2);
        return p;
    }
    private static int constant(int w,int h,float... rgba){
        int id=texture(w,h,GL_RGBA32F,GL_RGBA,GL_FLOAT,null);
        GL44.glClearTexImage(id,0,GL_RGBA,GL_FLOAT,rgba);
        return id;
    }
    private static int flatSheet(int w,int h,int mw,int mh){
        int planes=constant(mw,mh,0,0,.5f,.5f);
        int motion=constant(w,h,0,1023,Float.float16ToFloat((short)0x401),Float.float16ToFloat((short)0x400));
        int black=constant(w,h,0,0,0,0);
        bind(3,planes);bind(5,motion);bind(6,black);bind(8,black);glActiveTexture(GL_TEXTURE0);
        return planes;
    }
    @Test void reliefAtlasUsesDisplayCentresAndRejectsForeignHits() throws Exception {
        assertTrue(ShadowSampling.canRefineDirect(640,374,2560,1494));
        assertFalse(ShadowSampling.canRefineDirect(2560,1494,2560,1494));
        assertFalse(ShadowSampling.canRefineDirect(640,373,2560,1494));
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(32,30,"Display-centre direct refinement",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        try {
            int pipeline=composite(true,false);
            glUseProgram(pipeline);glUniform1i(glGetUniformLocation(pipeline,"DirectRefinementSampler"),4);
            flatSheet(32,30,8,8);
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
            String shader=source("optical_receiver.fsh");
            int pipeline=program(shader);glUseProgram(pipeline);
            String[] samplers={"ReceiverDistanceSampler","ReceiverMotionSampler","DepthSampler"};
            for(int i=0;i<3;i++)glUniform1i(glGetUniformLocation(pipeline,samplers[i]),i);
            float[] matrices=new float[32];for(int i=0;i<2;i++)for(int j=0;j<4;j++)matrices[i*16+j*5]=1;
            int buffer=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,buffer);glBufferData(GL_UNIFORM_BUFFER,matrices,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,0,buffer);glUniformBlockBinding(pipeline,glGetUniformBlockIndex(pipeline,"OpticalFrame"),0);
            // With identity view-from-clip the two rays hit z=.5 at x=+/- .25.
            FloatBuffer hit=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int i=0;i<2;i++)hit.put(.6f).put(0).put(.8f).put((float)Math.sqrt(.3125));hit.flip();
            FloatBuffer geometry=ByteBuffer.allocateDirect(8*4*16).order(ByteOrder.nativeOrder()).asFloatBuffer();
            FloatBuffer depths=ByteBuffer.allocateDirect(8*4*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            // Mapped sprite 1, zero wind, opaque Z face. Only depth differs.
            int zFace=(3<<8)|255;
            for(int i=0;i<32;i++){
                geometry.put(0).put(zFace).put(-Float.float16ToFloat((short)0x401)).put(Float.float16ToFloat((short)0x400));
                depths.put(i%8<4?.5f:.75f);
            }
            geometry.flip();depths.flip();
            int distances=texture(2,1,GL_RGBA32F,GL_RGBA,GL_FLOAT,hit),motion=texture(8,4,GL_RGBA16F,GL_RGBA,GL_FLOAT,geometry);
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
        int composite=0,vao=0,fbo=0;
        int mask=0,depth=0,nativeColor=0,reconstruction=0,target=0;
        try {
            composite=composite(false,false);
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            // Vary the neighbour's colour by row, keeping the shaded receiver unchanged.
            int[][] neighbour={{128,128,128},{32,128,64},{128,64,32},{64,32,128}};
            var maskPixels=ByteBuffer.allocateDirect(4*4*4);
            for(int y=0;y<4;y++)for(int x=0;x<4;x++){
                for(int c=0;c<3;c++)maskPixels.put((byte)(x==0?51:neighbour[y][c]));
                maskPixels.put((byte)255);
            }maskPixels.flip();
            mask=texture(4,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,maskPixels);
            var depthPixels=ByteBuffer.allocateDirect(8*4*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for(int y=0;y<4;y++)for(int x=0;x<8;x++)depthPixels.put(x<3?.5f:.8f);
            depthPixels.flip();depth=texture(8,4,GL_R32F,GL_RED,GL_FLOAT,depthPixels);
            var nativePixels=ByteBuffer.allocateDirect(8*4*4);
            for(int i=0;i<8*4;i++)nativePixels.put((byte)120).put((byte)120).put((byte)120).put((byte)255);
            nativePixels.flip();nativeColor=texture(8,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,nativePixels);
            reconstruction=flatSheet(8,4,4,4);
            bind(3,reconstruction);
            for(int row=0;row<4;row++)for(int x=1;x<4;x++)glTexSubImage2D(GL_TEXTURE_2D,0,x,row,1,1,GL_RGBA,GL_FLOAT,new float[]{0,0,.8f,.8f});
            glActiveTexture(GL_TEXTURE0);
            target=texture(8,4,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
            assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
            glViewport(0,0,8,4);bind(0,mask);bind(1,depth);bind(2,nativeColor);bind(3,reconstruction);
            var output=ByteBuffer.allocateDirect(8*4*4);
            // The left tap is centred at display coordinate 1, the right at 3.
            // At x=1 the surviving 75% is sufficient. At x=2 only 25% survives:
            // the low-confidence ramp reaches full support at .4, not at the first hit.
            double shaded=120*51./128, mass=(3-2.5)/2, t=mass/.4;
            int weak=(int)Math.round(120+(shaded-120)*t*t*(3-2*t));
            glUseProgram(composite);glDrawArrays(GL_TRIANGLES,0,3);glReadPixels(0,0,8,4,GL_RGBA,GL_UNSIGNED_BYTE,output);
            for(int y=0;y<4;y++)for(int c=0;c<3;c++){
                int row=4*y*8+c;
                assertEquals(Math.round(shaded),output.get(row+4)&255,"Supported shadow must reject the foreign tap");
                assertEquals(weak,output.get(row+8)&255,"Weak shadow must fade toward raster, never toward the other face");
                assertEquals(Math.round(120*neighbour[3-y][c]/128.),output.get(row+12)&255,"Neighbour must retain its own colour");
            }
            // Positive control: remove only the depth discontinuity. The same colours
            // must now contribute at their full bilinear weight on a continuous sheet.
            GL44.glClearTexImage(depth,0,GL_RED,GL_FLOAT,new float[]{.5f});
            GL44.glClearTexImage(reconstruction,0,GL_RGBA,GL_FLOAT,new float[]{0,0,.5f,.5f});
            glDrawArrays(GL_TRIANGLES,0,3);glReadPixels(0,0,8,4,GL_RGBA,GL_UNSIGNED_BYTE,output);
            for(int y=0;y<4;y++)for(int c=0;c<3;c++){
                double gain=(mass*51+(1-mass)*neighbour[3-y][c])/128.;
                assertEquals(Math.round(120*gain),output.get(4*(y*8+2)+c)&255,"Same-face colour must interpolate");
            }
            GL44.glClearTexImage(depth,0,GL_RED,GL_FLOAT,new float[]{.8f});
            glDrawArrays(GL_TRIANGLES,0,3);glReadPixels(0,0,8,4,GL_RGBA,GL_UNSIGNED_BYTE,output);
            for(int i=0;i<8*4;i++)for(int c=0;c<3;c++)assertEquals(120,output.get(i*4+c)&255,"No matching plane must preserve raster");
            assertEquals(GL_NO_ERROR,glGetError());
        } finally {
            if(target!=0)glDeleteTextures(target);if(reconstruction!=0)glDeleteTextures(reconstruction);
            if(nativeColor!=0)glDeleteTextures(nativeColor);if(depth!=0)glDeleteTextures(depth);if(mask!=0)glDeleteTextures(mask);
            if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(composite!=0)glDeleteProgram(composite);
            GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    private static int frozenR4Gain()throws Exception {
        // R4 returns a decoded gain or a fitted line, not a native gain packet.
        // This comparison disables contours on both sides. Keep the original tap
        // for lines, and re-encode the [0,1] gains with their input coverage tag.
        String r4=resource("reference/shadow-r4/shadow_reconstruct.fsh");
        return program(r4.replace("void main()", "void reconstructR4()")+"""

                void main() {
                    reconstructR4();
                    vec4 tap=texelFetch(InSampler,ivec2(gl_FragCoord.xy),0);
                    fragColor=fragColor.a>0.0 ? tap : vec4(fragColor.rgb*(128.0/255.0),tap.a);
                }
                """);
    }
    @Test void integratedCoverageAvoidsDoubleBlurWithoutChangingUnresolvedOrOpaqueSamples()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden integrated coverage comparison",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int composite=0,r4=0,vao=0,fbo=0;
        Path output=Path.of("build/leaf-antialias/far-edge-gpu");Files.createDirectories(output);
        try {
            composite=composite(false,false);
            r4=frozenR4Gain();
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            double[] error=new double[2],motionError=new double[2];long pixels=0,motionPixels=0,exactPixels=0;int cases=0;
            for(int scale:new int[]{3,4}) {
                int w=240,h=192,mw=w/scale,mh=h/scale;
                flatSheet(w,h,mw,mh);
                var white=ByteBuffer.allocateDirect(w*h*4);var depthData=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
                for(int i=0;i<w*h;i++){white.put((byte)200).put((byte)200).put((byte)200).put((byte)255);depthData.putFloat(.5f);}white.flip();depthData.flip();
                int nativeColor=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white),depth=texture(w,h,GL_R32F,GL_RED,GL_FLOAT,depthData);
                int mask=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null),filtered=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                int target=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                try {
                    for(int marker:new int[]{64,0,255})for(double slope:new double[]{.13,.31,.73,1.3}) {
                        byte[][] previous=null;double[] previousTruth=null;
                        for(int phase=0;phase<16;phase++) {
                            double intercept=w*.5-slope*h*.5+phase*.19;byte[][] frames=new byte[2][];
                            var maskData=ByteBuffer.allocateDirect(mw*mh*4);
                            for(int y=0;y<mh;y++)for(int x=0;x<mw;x++) {
                                double coverage=area((x+.5)*scale-slope*(h-(y+.5)*scale)-intercept,scale,Math.abs(slope)*scale);
                                if(marker==255)coverage=coverage>.5?1:0;
                                int value=(int)Math.round(128*(.4+.6*coverage));
                                maskData.put((byte)value).put((byte)value).put((byte)value).put((byte)marker);
                            }maskData.flip();bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,maskData);
                            bind(1,depth);bind(2,nativeColor);
                            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,filtered,0);glViewport(0,0,mw,mh);
                            glUseProgram(r4);glDrawArrays(GL_TRIANGLES,0,3);
                            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);glViewport(0,0,w,h);
                            for(int mode=0;mode<2;mode++) {
                                bind(0,mode==0?filtered:mask);
                                glUseProgram(composite);glDrawArrays(GL_TRIANGLES,0,3);
                                var data=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,data);
                                frames[mode]=new byte[data.remaining()];data.get(frames[mode]);
                            }
                            if(marker!=64){
                                assertArrayEquals(frames[0],frames[1],"Unresolved/opaque final pixels must not change");
                                for(int y=2;y<h-2;y++)for(int x=2;x<w-2;x++){
                                    double d=x+.5-slope*(y+.5)-intercept;
                                    if(marker==0||Math.abs(d)>2*scale*(1+slope))
                                        assertEquals(marker==0||d>0?200:80,frames[1][4*(x+y*w)]&255);
                                }
                                exactPixels+=(long)w*h;
                            }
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
                } finally {glDeleteTextures(nativeColor);glDeleteTextures(depth);glDeleteTextures(mask);glDeleteTextures(filtered);glDeleteTextures(target);}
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
            if(r4!=0)glDeleteProgram(r4);if(composite!=0)glDeleteProgram(composite);
            GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    @Test void straightEdgesImproveAndUnresolvedPatternsAreNotInventedAsLines()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden shadow reconstruction oracle",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int baseline=0,candidate=0,vao=0,fbo=0;
        Path output=Path.of("build/leaf-antialias/gpu-oracle");Files.createDirectories(output);
        try {
            baseline=composite(false,false);
            candidate=composite(false,true);
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            double oldError=0,newError=0;long pixels=0;int cases=0;
            double oldMotionError=0,newMotionError=0;long motionPixels=0;
            byte[][] previousFrames=null;byte[] previousReference=null;
            for(int scale:new int[]{2,3,4}) {
                int w=240,h=192,mw=w/scale,mh=h/scale;
                flatSheet(w,h,mw,mh);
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
                            bind(1,depth);bind(2,nativeColor);bind(7,aux);
                            if(mode==1) {
                                // Analytic signed normal and distance in native cell units.
                                float[] contour=new float[mw*mh*4];double length=Math.hypot(1,slope);
                                for(int y=0;y<mh;y++)for(int x=0;x<mw;x++){
                                    int k=4*(x+mw*y);
                                    double distance=((x+.5)-slope*(mh-y-.5)-intercept/scale)/length;
                                    float sign=distance>0?1:-1;
                                    contour[k]=sign;contour[k+1]=-1;
                                    contour[k+2]=(float)(sign*(4+Math.abs(distance))/length);
                                    contour[k+3]=(float)(contour[k+2]*slope);
                                }
                                glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_FLOAT,contour);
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
                    glUseProgram(candidate);glDrawArrays(GL_TRIANGLES,0,3);
                    var info=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,info);
                    for(int i=0;i<w*h;i++)assertEquals(200,info.get(4*i)&255,"Unresolved checkerboard must not become a line");
                    // Fine alpha can alias into a perfectly straight-looking coarse
                    // edge. The RT complexity flag must veto fitting even then.
                    checker.clear();
                    for(int y=0;y<mh;y++)for(int x=0;x<mw;x++) {
                        byte c=(byte)(x>mw/2+y/4-mh/8?128:51);
                        checker.put(c).put(c).put(c).put((byte)0);
                    }checker.flip();
                    bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,checker);
                    glDrawArrays(GL_TRIANGLES,0,3);info.clear();glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,info);
                    for(int i=0;i<w*h;i++)assertEquals(200,info.get(4*i)&255,"Aliased alpha edge must not become an invented line");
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
            if(baseline!=0)glDeleteProgram(baseline);if(candidate!=0)glDeleteProgram(candidate);
            GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
}
