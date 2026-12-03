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
class ShadowHeightMotionGpuTest {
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
        return p;
    }
    private static int texture(int width,int height,int format,int channels,int type,ByteBuffer pixels) {
        int texture=glGenTextures();glBindTexture(GL_TEXTURE_2D,texture);
        glTexImage2D(GL_TEXTURE_2D,0,format,width,height,0,channels,type,pixels);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);return texture;
    }
    private static void bind(int unit,int texture){glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,texture);}
    private static double area(double d,double a,double b) {
        if(Math.min(a,b)<1e-8)return Math.clamp(.5+d/Math.max(a,b),0,1);
        double z=Math.clamp(d+(a+b)*.5,0,a+b),x=Math.max(0,z-a),y=Math.max(0,z-b),q=Math.max(0,z-a-b);
        return Math.clamp((z*z-x*x-y*y+q*q)/(2*a*b),0,1);
    }
    private static double phaseIndependentWidth(double slope) {
        // The existing exact native-pixel coverage filter has different measured
        // 10-90 widths at pixel centres and between them. Enumerate its subpixel
        // phases, rather than comparing a moving edge with a phase-locked edge.
        double maximum=0;
        for(int phase=0;phase<256;phase++) {
            ByteBuffer row=ByteBuffer.allocate(32*4);
            for(int x=0;x<32;x++) {
                byte v=(byte)Math.round(200*(51./128.+(1.-51./128.)*area(x+.5-16-phase/256.,1.,Math.abs(slope))));
                row.put(v).put(v).put(v).put((byte)255);
            }
            maximum=Math.max(maximum,crossing(row,32,188)-crossing(row,32,92));
        }
        return maximum;
    }
    private static void image(Path path,byte[] data,int w,int h)throws Exception {
        var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){int p=(y*w+x)*4;image.setRGB(x,h-1-y,(data[p]&255)<<16|(data[p+1]&255)<<8|data[p+2]&255);}
        ImageIO.write(image,"png",path.toFile());
    }

    @Test void risingAndFallingKeepsSharpWorldEdgeMovingContinuously()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden continuous height edge regression",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        Path output=Path.of("build/leaf-antialias/height-edge-v2/gpu");Files.createDirectories(output);
        int baseline=0,candidate=0,composite=0,oldComposite=0,vao=0,fbo=0,ubo=0;
        try {
            baseline=program(Files.readString(Path.of("src/test/resources/assets/mcvulkanrt/reference/shadow-height/shadow_reconstruct.fsh")));
            candidate=program(source("shadow_reconstruct.fsh").replace("#version 330","#version 330\n#define SHADOW_MOTION 1"));
            glUseProgram(candidate);glUniform1i(glGetUniformLocation(candidate,"HistorySampler"),4);
            glUniformBlockBinding(candidate,glGetUniformBlockIndex(candidate,"ShadowMotion"),0);
            ubo=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,ubo);glBufferData(GL_UNIFORM_BUFFER,80,GL_STREAM_DRAW);glBindBufferBase(GL_UNIFORM_BUFFER,0,ubo);
            composite=program(source("terrain_shadow.fsh").replace("#version 330","#version 330\n#define SHADOW_RECONSTRUCTION 1"));
            oldComposite=program(Files.readString(Path.of("src/test/resources/assets/mcvulkanrt/reference/shadow-height/terrain_shadow.fsh")).replace("#version 330","#version 330\n#define SHADOW_RECONSTRUCTION 1"));
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            StringBuilder csv=new StringBuilder("route,scale,slope,frame,height,truth,oldEdge,newEdge,oldWidth,newWidth\n");
            double maxOld=0,maxNew=0,sqOld=0,sqNew=0;int cases=0,steps=0;double worstSharp=0,widthIncrease=0;StringBuilder groups=new StringBuilder();boolean groupsStable=true;
            for(int route=0;route<3;route++)for(int scale:new int[]{2,3,4})for(double sourceSlope:new double[]{-2.2,-1.3,-1.,-.73,-.5,-.31,-.13,0.,.13,.31,.5,.73,1.,1.3,2.2}) {
                int w=240,h=192,mw=w/scale,mh=h/scale;
                ByteBuffer white=ByteBuffer.allocateDirect(w*h*4),depthData=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
                for(int i=0;i<w*h;i++){white.put((byte)200).put((byte)200).put((byte)200).put((byte)255);depthData.putFloat(.5f);}white.flip();depthData.flip();
                int color=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,white),depth=texture(w,h,GL_R32F,GL_RED,GL_FLOAT,depthData);
                int mask=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null),oldAux=texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);
                int[] history={texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null),texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null)};
                int target=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                try {
                    double lastHeight=40,lastTheta=0,lastTruth=0;double[] last=new double[2];double groupOld=0,groupNew=0,groupWidthOld=0,groupWidthNew=0;
                    int frameCount=route==0?385:route==1?97:193;
                    for(int frame=0;frame<frameCount;frame++) {
                        double height=40-(route==1?12:4)*Math.sin(Math.PI*frame/(frameCount-1.));double zoom=40/height;
                        double theta=route==2?.1*Math.sin(Math.PI*2*frame/(frameCount-1.)):0;
                        double slope=(sourceSlope*Math.cos(theta)-Math.sin(theta))/(Math.cos(theta)+sourceSlope*Math.sin(theta));
                        double intercept=w*.5-slope*h*.5+(zoom*10-10)*scale;
                        ByteBuffer values=ByteBuffer.allocateDirect(mw*mh*4);
                        for(int y=0;y<mh;y++)for(int x=0;x<mw;x++){
                            byte c=(byte)(((x+.5)*scale-slope*(h-(y+.5)*scale)-intercept>0)?128:51);
                            values.put(c).put(c).put(c).put((byte)255);
                        }values.flip();bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,values);
                        bind(1,depth);bind(2,color);
                        double ratio=height/lastHeight;
                        // A planar perspective height change: x/y scale about the
                        // optical center plus translation of the fixed world edge.
                        double previousZoom=40/lastHeight;
                        double previousShift=(previousZoom*10-10)*scale;
                        double currentShift=(zoom*10-10)*scale;
                        double cosine=Math.cos(lastTheta-theta),sine=Math.sin(lastTheta-theta);
                        float[] matrix={ (float)(ratio*cosine),(float)(ratio*sine*w/h),0,0,
                            (float)(-ratio*sine*h/w),(float)(ratio*cosine),0,0, 0,0,1,0,
                            (float)(2*(previousShift-ratio*cosine*currentShift)/w),(float)(-2*ratio*sine*currentShift/h),0,1 };
                        FloatBuffer uniform=ByteBuffer.allocateDirect(80).order(ByteOrder.nativeOrder()).asFloatBuffer();
                        uniform.put(matrix).put(frame==0?0:1).put(0).put(0).put(0).flip();
                        glBindBuffer(GL_UNIFORM_BUFFER,ubo);glBufferSubData(GL_UNIFORM_BUFFER,0,uniform);
                        double truth=slope*(h/2+.5)+intercept;double[] edges=new double[2],widths=new double[2];
                        ByteBuffer referenceRow=ByteBuffer.allocateDirect(w*4);
                        for(int rx=0;rx<w;rx++) {
                            byte v=(byte)Math.round(200*(51./128.+(1.-51./128.)*area(rx+.5-truth,1.,Math.abs(slope))));
                            referenceRow.put(v).put(v).put(v).put((byte)255);
                        }
                        double referenceWidth=crossing(referenceRow,w,188)-crossing(referenceRow,w,92);
                        for(int mode=0;mode<2;mode++) {
                            int aux=mode==0?oldAux:history[frame&1];
                            bind(4,history[1-(frame&1)]);
                            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,aux,0);
                            glViewport(0,0,mw,mh);glUseProgram(mode==0?baseline:candidate);glDrawArrays(GL_TRIANGLES,0,3);
                            bind(3,aux);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
                            glViewport(0,0,w,h);glUseProgram(mode==0?oldComposite:composite);glDrawArrays(GL_TRIANGLES,0,3);
                            ByteBuffer row=ByteBuffer.allocateDirect(w*4);glReadPixels(0,h/2,w,1,GL_RGBA,GL_UNSIGNED_BYTE,row);
                            edges[mode]=crossing(row,w,140);
                            widths[mode]=crossing(row,w,188)-crossing(row,w,92);if(mode==1)worstSharp=Math.max(worstSharp,widths[mode]);
                            if(frame>0) {
                                double delta=edges[mode]-last[mode]-(truth-lastTruth);
                                if(mode==0){maxOld=Math.max(maxOld,Math.abs(delta));groupOld=Math.max(groupOld,Math.abs(delta));sqOld+=delta*delta;}
                                else{maxNew=Math.max(maxNew,Math.abs(delta));groupNew=Math.max(groupNew,Math.abs(delta));sqNew+=delta*delta;}
                            }
                            if(route==0&&scale==4&&sourceSlope==1.&&frame%48==0){
                                ByteBuffer all=ByteBuffer.allocateDirect(w*h*4);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,all);byte[] data=new byte[all.remaining()];all.get(data);
                                image(output.resolve((mode==0?"before-":"after-")+frame+".png"),data,w,h);
                            }
                        }
                        groupWidthOld=Math.max(groupWidthOld,widths[0]);groupWidthNew=Math.max(groupWidthNew,widths[1]);
                        csv.append(route).append(',').append(scale).append(',').append(slope).append(',').append(frame).append(',').append(height).append(',').append(truth).append(',').append(edges[0]).append(',').append(edges[1]).append(',').append(widths[0]).append(',').append(widths[1]).append('\n');
                        last=edges;lastHeight=height;lastTheta=theta;lastTruth=truth;if(frame>0)steps++;
                    }
                    double boundSlope=Math.abs(sourceSlope);
                    if(route==2)for(double angle:new double[]{-.1,.1})boundSlope=Math.max(boundSlope,Math.abs((sourceSlope*Math.cos(angle)-Math.sin(angle))/(Math.cos(angle)+sourceSlope*Math.sin(angle))));
                    double widthBound=Math.max(groupWidthOld,phaseIndependentWidth(boundSlope));
                    assertTrue(groupWidthNew<=widthBound+.08,"Additional blur beyond original or analytic native-pixel coverage: route="+route+" scale="+scale+" slope="+sourceSlope+" actual="+groupWidthNew+" bound="+widthBound);
                    widthIncrease=Math.max(widthIncrease,groupWidthNew-groupWidthOld);groups.append(route+","+scale+","+sourceSlope+","+groupOld+","+groupNew+","+groupWidthOld+","+groupWidthNew+"\n");groupsStable&=groupNew<=groupOld*1.05+.03;cases++;assertEquals(GL_NO_ERROR,glGetError());
                } finally {for(int t:new int[]{color,depth,mask,oldAux,history[0],history[1],target})glDeleteTextures(t);}
            }
            Path archive=output.resolve("runs/"+System.currentTimeMillis());Files.createDirectories(archive);
            for(String file:new String[]{"quality.txt","motion.csv","groups.csv"})if(Files.exists(output.resolve(file)))Files.copy(output.resolve(file),archive.resolve(file));
            String report="cases="+cases+" frames="+(steps+cases)+" oldMaxStepErrorPx="+maxOld+" newMaxStepErrorPx="+maxNew
                +" oldRmsStepErrorPx="+Math.sqrt(sqOld/steps)+" newRmsStepErrorPx="+Math.sqrt(sqNew/steps)+" max10to90WidthPx="+worstSharp+" maxWidthIncreasePx="+widthIncrease;
            Files.writeString(output.resolve("quality.txt"),report+"\n");Files.writeString(output.resolve("motion.csv"),csv);Files.writeString(output.resolve("groups.csv"),"route,scale,slope,oldMax,newMax,oldMaxWidth,newMaxWidth\n"+groups);System.out.println("HEIGHT_MOTION_GPU "+report);
            assertTrue(maxNew<maxOld*.5,"Must halve the worst step, not just improve the mean: "+report);
            assertTrue(sqNew<sqOld*.3,"Must improve moving-edge stability: "+report);
            assertTrue(groupsStable,"No individual route/slope/scale may regress: "+groups);
        } finally {
            if(ubo!=0)glDeleteBuffers(ubo);if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(baseline!=0)glDeleteProgram(baseline);if(candidate!=0)glDeleteProgram(candidate);if(composite!=0)glDeleteProgram(composite);if(oldComposite!=0)glDeleteProgram(oldComposite);
            GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    @Test void changedLightingMovingCastersAndInvalidDepthCannotReuseOldEdges()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden history rejection regression",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int before=0,after=0,ubo=0,vao=0,fbo=0;int[] textures=new int[4];
        try {
            before=program(Files.readString(Path.of("src/test/resources/assets/mcvulkanrt/reference/shadow-height/shadow_reconstruct.fsh")));
            after=program(source("shadow_reconstruct.fsh").replace("#version 330","#version 330\n#define SHADOW_MOTION 1"));
            glUseProgram(after);glUniform1i(glGetUniformLocation(after,"HistorySampler"),4);glUniformBlockBinding(after,glGetUniformBlockIndex(after,"ShadowMotion"),0);
            ubo=glGenBuffers();glBindBuffer(GL_UNIFORM_BUFFER,ubo);glBufferData(GL_UNIFORM_BUFFER,80,GL_STREAM_DRAW);glBindBufferBase(GL_UNIFORM_BUFFER,0,ubo);
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            int w=60,h=48;
            ByteBuffer depth=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());for(int i=0;i<w*h;i++)depth.putFloat(.5f);depth.flip();
            textures[0]=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);textures[1]=texture(w,h,GL_R32F,GL_RED,GL_FLOAT,depth);
            textures[2]=texture(w,h,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);textures[3]=texture(w,h,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);
            int cases=0;
            for(int mode=0;mode<8;mode++) {
                ByteBuffer mask=ByteBuffer.allocateDirect(w*h*4),history=ByteBuffer.allocateDirect(w*h*16).order(ByteOrder.nativeOrder());
                int marker=mode==1?128:mode==2?64:mode==3?0:255;
                for(int y=0;y<h;y++)for(int x=0;x<w;x++){
                    byte c=(byte)(x+.5+.5*(y+.5)>42?128:51);mask.put(c).put(c).put(c).put((byte)marker);
                    history.putFloat(.8944272f).putFloat(.4472136f).putFloat((float)((x+.5+.5*(y+.5)-40)/Math.sqrt(1.25)))
                        .putFloat(mode==4?.7f:mode==5?1:mode==6?0:.5f);
                }mask.flip();history.flip();
                bind(0,textures[0]);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,mask);
                bind(4,textures[3]);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_FLOAT,history);bind(1,textures[1]);
                FloatBuffer uniform=ByteBuffer.allocateDirect(80).order(ByteOrder.nativeOrder()).asFloatBuffer();
                uniform.put(new float[]{1,0,0,0,0,1,0,0,0,0,1,0,mode==7?4:0,0,0,1,mode==0?0:1,0,0,0}).flip();
                glBindBuffer(GL_UNIFORM_BUFFER,ubo);glBufferSubData(GL_UNIFORM_BUFFER,0,uniform);
                float[][] output=new float[2][];
                for(int path=0;path<2;path++){
                    glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,textures[2],0);glViewport(0,0,w,h);glUseProgram(path==0?before:after);glDrawArrays(GL_TRIANGLES,0,3);
                    FloatBuffer pixels=ByteBuffer.allocateDirect(w*h*16).order(ByteOrder.nativeOrder()).asFloatBuffer();glReadPixels(0,0,w,h,GL_RGBA,GL_FLOAT,pixels);output[path]=new float[pixels.remaining()];pixels.get(output[path]);
                }
                for(int i=0;i<w*h;i++)for(int channel=0;channel<3;channel++)assertEquals(output[0][i*4+channel],output[1][i*4+channel],0f,"history rejection mode="+mode+" pixel="+i);
                if(mode==1)for(int i=0;i<w*h;i++)if(output[1][i*4+3]>0)assertEquals(1f,output[1][i*4+3],"Moving caster line must never seed geometric history");
                cases++;assertEquals(GL_NO_ERROR,glGetError());
            }
            System.out.println("SHADOW_HISTORY_REJECTION_GPU cases="+cases+" rgbPixels="+(cases*w*h));
        } finally {
            for(int texture:textures)if(texture!=0)glDeleteTextures(texture);if(ubo!=0)glDeleteBuffers(ubo);if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(before!=0)glDeleteProgram(before);if(after!=0)glDeleteProgram(after);GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    private static double crossing(ByteBuffer row,int w,double level){
        for(int x=1;x<w;x++){double a=row.get((x-1)*4)&255,b=row.get(x*4)&255;if(a<level&&b>=level)return x-.5+(level-a)/(b-a);}
        throw new AssertionError("Missing edge crossing");
    }
}
