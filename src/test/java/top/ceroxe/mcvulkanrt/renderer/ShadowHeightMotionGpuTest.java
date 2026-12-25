package top.ceroxe.mcvulkanrt.renderer;
import java.nio.*;
import java.nio.file.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL33.*;
import static top.ceroxe.mcvulkanrt.renderer.ShadowReconstructionGpuTest.constant;
@Tag("native")
class ShadowHeightMotionGpuTest {
    // Like a native short sun link, query visibility only. The compositor
    // receives the quantized bracket, never the analytic equation or old pose.
    private static float bracket(double start,double step){
        boolean lit=start>0;
        if(lit==(start+step>0))return 0;
        int lo=0,hi=128;
        while(hi-lo>1){int mid=(lo+hi)/2;if((start+mid*step/128.>0)==lit)lo=mid;else hi=mid;}
        return -hi;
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
        int baseline=0,composite=0,oldComposite=0,vao=0,fbo=0;
        try {
            baseline=program(Files.readString(Path.of("src/test/resources/assets/mcvulkanrt/reference/shadow-height/shadow_reconstruct.fsh")));
            composite=ShadowReconstructionGpuTest.composite(false,true);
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
                int plane=constant(mw,mh,0,0,.5f,.5f),material=constant(w,h,0,0,0,0);
                int motion=constant(w,h,0,1023,Float.float16ToFloat((short)0x401),Float.float16ToFloat((short)0x400));
                int links=texture(mw,mh,GL_RGBA16F,GL_RGBA,GL_FLOAT,null);
                ByteBuffer values=ByteBuffer.allocateDirect(mw*mh*4);
                FloatBuffer profiles=ByteBuffer.allocateDirect(mw*mh*16).order(ByteOrder.nativeOrder()).asFloatBuffer();
                int target=texture(w,h,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
                try {
                    double lastTruth=0;double[] last=new double[2];double groupOld=0,groupNew=0,groupWidthOld=0,groupWidthNew=0;
                    int frameCount=route==0?385:route==1?97:193;
                    for(int frame=0;frame<frameCount;frame++) {
                        double height=40-(route==1?12:4)*Math.sin(Math.PI*frame/(frameCount-1.));double zoom=40/height;
                        double theta=route==2?.1*Math.sin(Math.PI*2*frame/(frameCount-1.)):0;
                        double slope=(sourceSlope*Math.cos(theta)-Math.sin(theta))/(Math.cos(theta)+sourceSlope*Math.sin(theta));
                        double intercept=w*.5-slope*h*.5+(zoom*10-10)*scale;
                        values.clear();profiles.clear();
                        for(int y=0;y<mh;y++)for(int x=0;x<mw;x++){
                            double distance=(x+.5)*scale-slope*(h-(y+.5)*scale)-intercept;
                            byte c=(byte)(distance>0?128:51);
                            values.put(c).put(c).put(c).put((byte)255);
                            float u=x+1<mw?bracket(distance,scale):0,v=y+1<mh?bracket(distance,slope*scale):0;
                            profiles.put((distance>0?1:-1)*(u==0&&v==0?1:1.5f)).put(0).put(u).put(v);
                        }values.flip();bind(0,mask);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,values);
                        profiles.flip();bind(7,links);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_FLOAT,profiles);
                        bind(1,depth);bind(2,color);bind(5,motion);bind(6,material);bind(8,material);
                        double truth=slope*(h/2+.5)+intercept;double[] edges=new double[2],widths=new double[2];
                        ByteBuffer referenceRow=ByteBuffer.allocateDirect(w*4);
                        for(int rx=0;rx<w;rx++) {
                            byte v=(byte)Math.round(200*(51./128.+(1.-51./128.)*area(rx+.5-truth,1.,Math.abs(slope))));
                            referenceRow.put(v).put(v).put(v).put((byte)255);
                        }
                        double referenceWidth=crossing(referenceRow,w,188)-crossing(referenceRow,w,92);
                        for(int mode=0;mode<2;mode++) {
                            if(mode==0){
                                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,oldAux,0);
                                glViewport(0,0,mw,mh);glUseProgram(baseline);glDrawArrays(GL_TRIANGLES,0,3);
                            }
                            bind(3,mode==0?oldAux:plane);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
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
                        last=edges;lastTruth=truth;if(frame>0)steps++;
                    }
                    double boundSlope=Math.abs(sourceSlope);
                    if(route==2)for(double angle:new double[]{-.1,.1})boundSlope=Math.max(boundSlope,Math.abs((sourceSlope*Math.cos(angle)-Math.sin(angle))/(Math.cos(angle)+sourceSlope*Math.sin(angle))));
                    double widthBound=Math.max(groupWidthOld,phaseIndependentWidth(boundSlope));
                    assertTrue(groupWidthNew<=widthBound+.08,"Additional blur beyond original or analytic native-pixel coverage: route="+route+" scale="+scale+" slope="+sourceSlope+" actual="+groupWidthNew+" bound="+widthBound);
                    widthIncrease=Math.max(widthIncrease,groupWidthNew-groupWidthOld);groups.append(route+","+scale+","+sourceSlope+","+groupOld+","+groupNew+","+groupWidthOld+","+groupWidthNew+"\n");groupsStable&=groupNew<=groupOld*1.05+.03;cases++;assertEquals(GL_NO_ERROR,glGetError());
                } finally {for(int t:new int[]{color,depth,mask,oldAux,links,motion,plane,material,target})glDeleteTextures(t);}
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
            if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(baseline!=0)glDeleteProgram(baseline);if(composite!=0)glDeleteProgram(composite);if(oldComposite!=0)glDeleteProgram(oldComposite);
            GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    @Test void changedLightingMovingCastersAndInvalidDepthCannotReuseOldEdges()throws Exception {
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"Hidden history rejection regression",0,0);assertNotEquals(0,window);
        GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
        int after=0,vao=0,fbo=0;int[] textures=new int[8];
        try {
            after=ShadowReconstructionGpuTest.composite(false,true);
            assertEquals(-1,glGetUniformLocation(after,"HistorySampler"));
            vao=glGenVertexArrays();glBindVertexArray(vao);fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);glDisable(GL_FRAMEBUFFER_SRGB);
            int w=61,h=49,mw=19,mh=23;
            textures[0]=texture(mw,mh,GL_RGBA8,GL_RGBA,GL_UNSIGNED_BYTE,null);
            textures[1]=constant(w,h,.5f,0,0,0);textures[2]=constant(w,h,1,1,1,1);
            textures[3]=constant(mw,mh,0,0,.5f,.5f);textures[4]=constant(w,h,0,0,0,0);
            textures[5]=constant(w,h,0,1023,Float.float16ToFloat((short)0x401),Float.float16ToFloat((short)0x400));
            textures[6]=constant(w,h,0,0,0,0);textures[7]=constant(mw,mh,0,0,0,0);
            for(int i=0;i<8;i++)if(i!=4)bind(i,textures[i]);bind(8,textures[6]);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,textures[4],0);
            glViewport(0,0,w,h);glUseProgram(after);
            int cases=0;
            for(int mode=0;mode<8;mode++) {
                ByteBuffer mask=ByteBuffer.allocateDirect(mw*mh*4);
                int marker=mode==1?128:mode==2?64:mode==3?0:255;
                float z=switch(mode){case 4->.7f;case 5->Float.NaN;case 6->0;default->.5f;};
                GL44.glClearTexImage(textures[3],0,GL_RGBA,GL_FLOAT,new float[]{0,0,z,z});
                for(int y=0;y<mh;y++)for(int x=0;x<mw;x++){
                    byte c=(byte)(((mode&1)==0)==(x<mw/2)?51:128);
                    mask.put(c).put(c).put(c).put((byte)marker);
                }
                mask.flip();bind(0,textures[0]);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,mw,mh,GL_RGBA,GL_UNSIGNED_BYTE,mask);
                glDrawArrays(GL_TRIANGLES,0,3);
                float[] pixels=new float[w*h*4];glReadPixels(0,0,w,h,GL_RGBA,GL_FLOAT,pixels);
                for(int y=0;y<h;y++)for(int x=0;x<w;x++){
                    boolean invalid=marker==0||z!=.5f;
                    if(!invalid&&Math.abs(x-w/2)<5)continue;
                    float expected=!invalid&&((mode&1)==0)==(x<w/2)?51/128f:1f;
                    for(int c=0;c<3;c++)assertEquals(expected,pixels[(y*w+x)*4+c],1.e-5f,"current evidence mode="+mode+" x="+x+" y="+y);
                }
                cases++;assertEquals(GL_NO_ERROR,glGetError());
            }
            System.out.println("SHADOW_HISTORY_REJECTION_GPU cases="+cases+" rgbPixels="+(cases*w*h));
        } finally {
            for(int texture:textures)if(texture!=0)glDeleteTextures(texture);if(fbo!=0)glDeleteFramebuffers(fbo);if(vao!=0)glDeleteVertexArrays(vao);
            if(after!=0)glDeleteProgram(after);GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    private static double crossing(ByteBuffer row,int w,double level){
        for(int x=1;x<w;x++){double a=row.get((x-1)*4)&255,b=row.get(x*4)&255;if(a<level&&b>=level)return x-.5+(level-a)/(b-a);}
        throw new AssertionError("Missing edge crossing");
    }
}
