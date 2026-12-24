package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class CutoutFootprintGpuTest {
    private static int texture(String name,int side,float... rgba){
        return plane(name,side,side,rgba);
    }

    private static int plane(String name,int width,int height,float... rgba){
        int id=glCreateTextures(GL_TEXTURE_2D);glTextureStorage2D(id,1,GL_RGBA32F,width,height);
        glTextureParameteri(id,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(id,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glClearTexImage(id,0,GL_RGBA,GL_FLOAT,rgba);
        if(name!=null)glBindTextureUnit(DisplayShaderLayout.samplerSlot(name),id);
        return id;
    }

    private static float payload(int field){
        return Float.float16ToFloat((short)(((field&0x4000)<<1)+(field&0x3fff)+0x400));
    }

    private static float probe(int packet,int low,int high,int codes){
        glClearTexImage(packet,0,GL_RGBA,GL_FLOAT,new float[]{-Float.float16ToFloat((short)(0x6800+(codes&4095))),
                payload(codes>>>12),payload(low*1057),payload(high*1057)});
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] result=new float[4];glReadPixels(4,4,1,1,GL_RGBA,GL_FLOAT,result);
        assertEquals(GL_NO_ERROR,glGetError());assertEquals(13f,result[3]);return result[0];
    }

    private static void withReceiver(boolean reconstruction,int side,Runnable test){
        withReceiver(reconstruction,side,Set.of(),test);
    }

    private static void withReceiver(boolean reconstruction,int side,Set<String> flags,Runnable test){
        assertTrue(GLFW.glfwInit());GLFW.glfwDefaultWindowHints();GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        long window=GLFW.glfwCreateWindow(9,9,"Cutout footprint",0,0);assertNotEquals(0,window);
        try {
            GLFW.glfwMakeContextCurrent(window);GL.createCapabilities();
            if(!RenderSystem.isOnRenderThread())RenderSystem.initRenderThread();
            int program=glCreateProgram();
            var defines=new ShaderDefines(Map.of("FLOAT_GAIN","1","DEBUG_SPECULAR","0","DIRECTIONAL_SPECULAR","0",
                    "OPTICAL_DIFFUSE","1","SHADOW_RECONSTRUCTION",reconstruction?"1":"0","SUN_PENUMBRA","1","RECEIVER_TRACE","2"),flags);
            for(var stage:ShaderType.values()){
                var id=Identifier.fromNamespaceAndPath("mcvulkanrt",stage==ShaderType.VERTEX?"core/screenquad":"core/terrain_shadow");
                try(var shader=PrecompiledDisplayShaders.loadOpenGl(id,stage,defines)){glAttachShader(program,shader.getShaderId());}
            }
            glLinkProgram(program);assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
            glUseProgram(program);glBindVertexArray(glGenVertexArrays());glBindFramebuffer(GL_FRAMEBUFFER,glGenFramebuffers());
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture(null,side,0,0,0,0),0);glViewport(0,0,side,side);
            float[] frame=new float[312+FeatureShadowMask.BYTES/4];for(int i=0;i<3;i++)for(int j=0;j<4;j++)frame[16*i+5*j]=1;
            frame[48]=.60f;
            int buffer=glCreateBuffers();glNamedBufferData(buffer,frame,GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"),buffer);
            texture("DepthSampler",side,.02f,0,0,0);
            texture("DirectRefinementSampler",side,0,0,0,0);
            texture("EmitterCellSampler",1,0,0,0,0);
            test.run();
        } finally { GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate(); }
    }

    private static float[] directAt(int x,int y){
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] result=new float[4];glReadPixels(x,y,1,1,GL_RGBA,GL_FLOAT,result);
        assertEquals(GL_NO_ERROR,glGetError());return result;
    }

    private static float direct(int y){return directAt(6,y)[0];}

    @Test void quarterGridKeepsTheShadowOnTheSameBladeAcrossWindPhases(){
        withReceiver(true,9,()->{
            // Recorded reverse projection, view rotation and vector projection. Only the
            // raster depth and wind phase change; all RT samples stay fixed at frame 15.
            float[] frame={
                1.3629959f,0,0,0,0,.795435811f,0,0,0,0,0,19.999511f,0,0,-1,.00048828125f,
                .510542989f,.152266681f,-.846262753f,0,-7.4505806e-9f,.98419559f,.177084714f,0,
                .859852135f,-.0904093683f,.502474189f,0,0,0,0,1,
                .37457412f,.191425479f,-2.0661217e-5f,.846262753f,-5.4663265e-9f,1.2373036f,4.323463e-6f,-.177084714f,
                .630854529f,-.113660168f,1.22677362e-5f,-.502474189f,0,0,.0500012226f,0,.60f,0,0,0};
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),0,frame);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"ReconstructionSampler","IndirectSampler","PenumbraSampler","DirectRefinementSampler"})
                plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1299,695,1,1);
            // The perpendicular sheet passes through the receiver only at one phase.
            put(planes,323,197,-.00216247048f,.00087675406f,.00610152865f,.00602864707f);
            put(gain,323,197,.205078125f,.23291015625f,.32421875f,0);
            put(planes,328,203,.03065457754f,.00080751616f,.00561775966f,.00636077253f);
            put(planes,328,204,.03065457381f,.00080751599f,.00561775872f,.00635645352f);
            float[] shadow={.1790771484375f,.205078125f,.29248046875f,.2509765625f};
            for(int y=203;y<=204;y++)put(gain,328,y,shadow);
            float[] z={.00601015147f,.00600751443f,.00600588880f,.00600373605f};
            float[] wind={.273681641f,.311279297f,.335205078f,.366210938f};
            float[] observed=new float[4];
            for(int i=0;i<4;i++){
                put(depth,1299,695,z[i],0,0,0);
                put(motion,1299,695,wind[i],-1243,0,0);
                observed[i]=directAt(1299,695)[0];
            }
            System.out.println("QUARTER_BLADE_GAIN "+java.util.Arrays.toString(observed));
            for(float value:observed)assertEquals(shadow[0],value,1e-4f,"same-plane shadow, not neutral or the crossing sheet");
            // Same blade, adjacent pixel: nearest shadow sample at 0.5012 and 0.4978 blocks.
            float[] boundary=bladePhases(depth,motion,1298,796,-1243,
                    new float[]{.00599537231f,.00599835720f},new float[]{.172241211f,.129394531f});
            // The projected vertical straddles a half-texel, but the same pair is present.
            float[] slit=bladePhases(depth,motion,1319,792,-1243,
                    new float[]{.00653124275f,.00653546350f},new float[]{-.221435547f,-.27734375f});
            System.out.println("QUARTER_BLADE_SLIT "+java.util.Arrays.toString(slit));
            // A grazing view separates the nearest same-plane texel from the
            // projected vertical by more than the width of the search strip.
            float[] diagonal=bladePhases(depth,motion,1300,787,-1243,
                    new float[]{.00605031522f,.00604749098f},new float[]{.209472656f,.25f});
            System.out.println("QUARTER_BLADE_DIAGONAL "+java.util.Arrays.toString(diagonal));
            // A bright blade at a grid transition. The nearby pair stays lit while the
            // primary weight drops below .01; a darker, more distant pair is also visible.
            glClearTexImage(planes,0,GL_RGBA,GL_FLOAT,new float[4]);
            put(planes,319,195,-.00228712428f,.00092729379f,.00645465404f,.00641607773f);
            put(planes,319,196,-.00228712428f,.00092729379f,.00645465404f,.00641111936f);
            put(planes,318,199,-.00228712428f,.00092729379f,.00645465404f,.00640338985f);
            put(planes,318,200,-.00228712428f,.00092729379f,.00645465404f,.00639843103f);
            put(gain,319,195,1.099609375f,.951171875f,.667480469f,.2509765625f);
            put(gain,319,196,.9990234375f,.870117188f,.637695313f,0);
            for(int y=199;y<=200;y++)put(gain,318,y,.184570313f,.212280273f,.303710938f,0);
            float[] bright=bladePhases(depth,motion,1279,781,-1499,
                    new float[]{.00642005214f,.00642033899f,.00642055459f},new float[]{-.91015625f,-.945800781f,-.972167969f});
            System.out.println("QUARTER_BLADE_BOUNDARY "+java.util.Arrays.toString(boundary)+" nearLit="+java.util.Arrays.toString(bright));
            assertAll(()->{for(float v:boundary)assertEquals(shadow[0],v,.001f,"continuous same-sheet shadow");},
                    ()->{for(float v:slit)assertEquals(shadow[0],v,.001f,"subpixel vertical motion must retain the shadow");},
                    ()->{for(float v:diagonal)assertEquals(shadow[0],v,.001f,"diagonal same-sheet shadow");},
                    ()->{for(float v:bright)assertTrue(v>=.999f&&v<=1.1f,"nearest lit pair must remain lit");});
        });
    }

    private static float[] bladePhases(int depth,int motion,int x,int top,int code,float[] z,float[] wind){
        int y=1493-top;
        glScissor(x,y,1,1);
        float[] values=new float[z.length];
        for(int i=0;i<z.length;i++){
            put(depth,x,y,z[i],0,0,0);
            put(motion,x,y,wind[i],code,0,0);
            values[i]=directAt(x,y)[0];
        }
        return values;
    }

    private static void put(int texture,int x,int y,float... rgba){
        glTextureSubImage2D(texture,0,x,y,1,1,GL_RGBA,GL_FLOAT,rgba);
    }

    @Test void horizontalAndVerticalThinShadowUsePackedInteriorGain(){
        withReceiver(false,16,()->{
            int path=14;
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,0,0);
            texture("IndirectSampler",4,0,0,0,0);
            texture("InSampler",4,1,1,1,1);
            int packets=texture("PenumbraSampler",4,1,0,0,0);
            float packed=Float.float16ToFloat((short)(0x400+12+31*(15+31*18)));
            for(int x=1;x<=2;x++)
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,271,-packed});
            float[] color=directAt(8,7);
            float darkWeight=3f/8f;
            assertArrayEquals(new float[]{1-.6f*darkWeight,1-.5f*darkWeight,1-.4f*darkWeight,path},color,1e-5f,"partially covered horizontal shadow");
            glTextureSubImage2D(packets,0,1,2,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,271,-packed});
            color=directAt(8,7);
            assertArrayEquals(new float[]{.4f,.5f,.6f,path},color,1e-5f,"both receiver rows shadowed");
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[]{1,0,0,0});
            for(int x=1;x<=2;x++)
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,-packed,271});
            color=directAt(8,7);
            assertArrayEquals(new float[]{.4f,.5f,.6f,path},color,1e-5f,"vertical dark run");
            for(float value:new float[]{-42624f,0f,-65504f}){
                for(int x=1;x<=2;x++)
                    glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1.5f,.17f,value,271});
                assertEquals(value==-42624f?213f/511f:1f,directAt(8,7)[0],1e-5f,"neutral or invalid payload "+value);
            }
        });
    }

    @Test void adjacentCrossingsKeepTheInteriorOfAProjectedBlockCorner(){
        withReceiver(true,9,()->{
            // Recorded on a horizontal sandstone receiver. One crossing is on
            // the Z wall, the other on the projected X wall, not one diagonal.
            float[] frame=new float[52];
            float[] view={1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                    -.024432063f,.35010284f,-.93639255f,205,0,.93667215f,.35020739f,128,
                    .9997015f,.0085562915f,-.022884846f,329,.9817313f,.23246989f,.72907573f,.00465f};
            System.arraycopy(view,0,frame,0,view.length);
            frame[48]=.3849694f;frame[50]=-.184574f;
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame")),0,frame);
            plane("DepthSampler",2560,1494,.00154406775f,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,1,0,0,0);
            for(String name:new String[]{"IndirectSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            for(int x=72;x<=73;x++){
                put(planes,x,210,0,-.00261754f,.00120593f,.00153487f);
                put(planes,x,211,0,-.00261754f,.00120593f,.00154887f);
            }
            put(gain,72,211,.41723633f,.41723633f,.41723633f,1);
            put(packets,72,210,1.5f,.16f,0,1);
            put(packets,72,211,-1.5f,.47f,496,508);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(292,650,1,1);
            float[] color=directAt(292,650);
            assertEquals(14,color[3]);
            assertEquals(.41723633f,color[0],.025f,"interior must not be cut away by the chord");
        });
    }

    @Test void partialCellUsesItsOnlyCertifiedReceiverBoundary(){
        withReceiver(false,32,()->{
            int planes=texture("ReceiverPlaneSampler",8,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",32,0,1023,0,0);
            texture("IndirectSampler",8,0,0,0,0);
            int gain=texture("InSampler",8,1,1,1,1);
            int packets=texture("PenumbraSampler",8,0,0,0,0);
            // Only q->s has a measured crossing. Both endpoints are on the
            // target receiver; p/r have no contour information.
            put(packets,4,3,1.5f,.03f,0,3);
            put(packets,4,4,-1.5f,.03f,0,0);
            put(gain,4,4,.47f,.47f,.47f,1);
            assertEquals(26,directAt(17,14)[3]);
            assertEquals(.47f,directAt(17,14)[0],1e-3f,"measured boundary resolves the dark side in its own column");
            put(planes,4,4,0,0,0,0);
            assertEquals(1f,directAt(17,14)[0],1e-4f,"reject a link whose endpoint is not the target receiver");
        });
    }

    private static void reviewCamera(){
            // sheetWeight reconstructs the world normal with the vector projection.
            float[] frame={
                1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                -.024432063f,.35010284f,-.93639255f,193,0,.93667215f,.35020739f,128,
                .9997015f,.0085562915f,-.022884846f,329,.81869649f,.23246989f,.43181757f,.00465f,
                -.0179252653f,.440139653f,-2.28617052e-5f,.936392546f,0,1.17755844f,8.55019414e-6f,-.350207388f,
                .733458921f,.010756734f,-5.58725716e-7f,.0228848457f,0,0,.0500012226f,0,.3849694f,0,0,0};
            int buffer=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(buffer,0,frame);
    }

    @Test void measuredGroundFootprintDoesNotPumpAgainstAnOccludingWall(){
        withReceiver(true,9,()->{
            reviewCamera();
            int depth=plane("DepthSampler",2560,1494,.0011407788f,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,0,1);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            for(String name:new String[]{"IndirectSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            put(planes,268,199,-.008080233f,-.000040359864f,-.00016012315f,.0011429871f);
            put(planes,269,199,0,-.0021618512f,.00099173666f,.0011362454f);
            put(planes,268,200,0,-.0021618516f,.00099173677f,.0011478064f);
            put(planes,269,200,0,-.0021618512f,.00099173666f,.0011478062f);
            put(packets,269,199,1,0,0,0);
            put(packets,268,200,-1.5f,.030792236f,384,0);
            put(packets,269,200,1,0,0,0);
            float dark=.47045898f;
            put(gain,268,200,dark,dark,dark,.5019531f);
            // Freeze the entire frame-53 footprint, including the measured crossing.
            // Move only the query on Y=111; the second phase uses frame 54's raster depth.
            put(depth,1074,693,.0011465701f,0,0,0);
            glScissor(1074,693,5,3);
            float a=directAt(1075,695)[0],b=directAt(1074,693)[0],lit=directAt(1078,695)[0];
            put(planes,268,200,0,0,0,0);
            float rejected=directAt(1075,695)[0];
            assertAll(()->assertEquals(a,b,.0001f,"same shadow, different phase"),
                    ()->assertEquals(dark,a,.0001f,"no gray band on the dark side"),
                    ()->assertEquals(1f,lit,.0001f,"retain daylight"),
                    ()->assertEquals(1f,rejected,.0001f,"no borrowing from a foreign plane"));
        });
    }

    @Test void grazingGroundCrossingStaysOnTheProjectedBlockFace(){
        withReceiver(true,9,()->{
            reviewCamera();
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(frame,19*4,new float[]{194});
            glNamedBufferSubData(frame,50*4,new float[]{-.18457307f});
            int depth=plane("DepthSampler",2560,1494,.0007124613f,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,0,1);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            for(String name:new String[]{"IndirectSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            // 57/58: both crossing brackets include Z=343. The screen-space
            // ordinate of the same ground point moves by a display pixel.
            put(planes,361,162,0,-.0021618516f,.00099173677f,.0007085f);
            put(planes,362,162,0,-.0021618516f,.00099173677f,.0007085f);
            put(planes,361,163,0,-.0021618516f,.00099173677f,.00072006f);
            put(planes,362,163,0,-.00229503f,.00105434f,.00076592f);
            put(packets,361,162,-1.5f,.012550354f,0,480);
            put(packets,362,162,-1,0,0,0);
            put(packets,361,163,1,0,0,0);
            put(packets,362,163,-1,0,0,0);
            put(gain,361,162,.4411621f,.4416504f,.4416504f,1);
            put(gain,362,162,.4387207f,.43896484f,.439209f,1);
            put(gain,361,163,.9990234f,.9995117f,.9995117f,1);
            put(gain,362,163,.4526367f,.4526367f,.4526367f,.25097656f);
            put(depth,1446,842,.0007153552f,0,0,0);
            glScissor(1446,842,1,2);
            glNamedBufferSubData(frame,28*4,new float[]{.48516415f,.23246989f,.44810569f});
            float a=directAt(1446,843)[0];
            glNamedBufferSubData(frame,28*4,new float[]{.65178107f,.23246989f,.45217772f});
            float b=directAt(1446,842)[0];
            assertEquals(.4411621f,a,.001f);
            assertTrue(b-a<.06f && b>=a-.001f,"only the pixel footprint that straddles Z=343 may brighten: "+a+" -> "+b);
        });
    }

    // World visibility is a function of the current caster depth, not an
    // observation published by the first invocation to win a screen cell.
    private static void withWorld(java.util.function.BiConsumer<Integer,Integer> test){
        withReceiver(true,9,Set.of("WORLD_OCCLUSION"),()->{
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(frame,208,new float[]{0,1,0,.5f});
            int[] table=new int[256];for(int i=0;i<256;i++)table[i]=0xff000000|(i/16)*0x111111;
            glNamedBufferSubData(frame,224,table);
            int params=glCreateBuffers();
            glNamedBufferData(params,new float[]{0,1,0,0,0,1,0,1, 0,0,0,0, 1,8,4096,0, 0,0,0,0},GL_DYNAMIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER,DisplayShaderLayout.BLOCKS.indexOf("ShadowMotion"),params);
            int depth=glCreateTextures(GL_TEXTURE_2D_ARRAY);glTextureStorage3D(depth,1,GL_DEPTH_COMPONENT32F,16,16,2);
            glTextureParameteri(depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTextureParameteri(depth,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glBindTextureUnit(DirectionalCasterField.UNIT,depth);
            glClearTexImage(depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{.51f});
            texture("ReceiverMotionSampler",9,0,767,0,15);
            texture("ReceiverPlaneSampler",3,0,0,.02f,.02f);
            texture("InSampler",3,1,1,1,1);texture("PenumbraSampler",3,1,0,0,0);
            texture("IndirectSampler",3,0,0,0,0);
            test.accept(depth,params);
        });
    }
    @Test void staticSkyUsesRasterResponseThroughGridTurnover(){
        withWorld((depth,params)->{
            assertEquals(.5f,directAt(4,4)[0],1e-4f);
            texture("InSampler",3,.2f,.7f,.9f,1);texture("PenumbraSampler",3,-1,0,0,0);
            assertEquals(.5f,directAt(4,4)[0],1e-4f,"changing RT lattice cannot move the shadow");
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(frame,208,new float[]{0,1,0,.25f});
            assertEquals(.75f,directAt(4,4)[0],1e-4f,"light source updates without rebuilding geometry");
            texture("ReceiverMotionSampler",9,0,767,3,15);
            assertEquals(.8f,directAt(4,4)[0],1e-4f,"current block light shields sky");
            glClearTexImage(depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{0});
            assertEquals(1f,directAt(4,4)[0],1e-4f,"removed obstruction cannot leave history");
        });
    }
    @Test void colouredTransmissionOnlyFiltersUnblockedSky(){
        withWorld((depth,params)->{
            int filter=glCreateTextures(GL_TEXTURE_2D_ARRAY);
            glTextureStorage3D(filter,1,GL_RGBA8,16,16,2);
            glTextureParameteri(filter,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glTextureParameteri(filter,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            glBindTextureUnit(14,filter);
            glNamedBufferSubData(params,60,new float[]{1});
            glClearTexImage(filter,0,GL_RGBA,GL_FLOAT,new float[]{1,.5f,0,1});
            assertEquals(.5f,directAt(4,4)[0],.001f,"an opaque surface still blocks filtered light");
            glClearTexImage(depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{0});
            float[] pixel=directAt(4,4);
            assertEquals(1f,pixel[0],.001f);assertEquals(.75f,pixel[1],.002f);assertEquals(.5f,pixel[2],.001f);
        });
    }
    @Test void localLightQueriesItsOwnProjectionEvenWithoutScreenSupport(){
        withWorld((depth,params)->{
            int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            int[] table=new int[256];for(int i=0;i<256;i++)table[i]=0xff000000|(i%16+1)*0x0f0f0f;
            glNamedBufferSubData(frame,224,table);
            glNamedBufferSubData(frame,112,new float[]{.5f,.5f,.5f});
            glNamedBufferSubData(params,72,new float[]{1,1});
            texture("ReceiverMotionSampler",9,0,767,5,0);
            // One box two blocks above the horizontal receiver. Face -Y.
            int array=glCreateTextures(GL_TEXTURE_2D_ARRAY);
            glTextureStorage3D(array,1,GL_DEPTH_COMPONENT16,48,32,1);
            glTextureParameteri(array,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glBindTextureUnit(LocalCasterField.UNIT,array);
            glClearTexImage(array,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{0});
            int grid=glCreateBuffers();float[] data=new float[23];
            data[0]=Float.intBitsToFloat(1);data[1]=Float.intBitsToFloat(11);data[2]=Float.intBitsToFloat(1);
            data[5]=Float.intBitsToFloat(10);data[6]=Float.intBitsToFloat(1);data[10]=Float.intBitsToFloat(11);
            data[11]=data[13]=.5f;data[12]=2.5f;data[14]=15;data[15]=data[16]=data[17]=.5f;data[18]=data[19]=1;data[20]=.5f;data[21]=.25f;data[22]=Float.intBitsToFloat(1);
            glNamedBufferData(grid,data,GL_STATIC_DRAW);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,3,grid);
            float[] first=directAt(4,4);
            assertTrue(first[0]>2 && first[0]>first[1] && first[1]>first[2]);
            texture("InSampler",3,.1f,.2f,.3f,1);texture("PenumbraSampler",3,-1,0,0,0);
            assertArrayEquals(first,directAt(4,4),.00001f);
            glClearTexSubImage(array,0,16,16,0,16,16,1,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{.125f});
            assertEquals(1f/6,directAt(4,4)[0],.001f,"a real blocker must replace baked host light");
            // Just below a campfire, the supporting stair occludes -Y but
            // not +X. The same receiver footprint straddles the two faces.
            glNamedBufferSubData(grid,44,new float[]{-1.49999f});
            float left=directAt(4,4)[0];
            glNamedBufferSubData(grid,44,new float[]{-1.50001f});
            float right=directAt(4,4)[0];
            assertEquals(left,right,.002f,"a one-sided cube edge must not switch the whole footprint");
            assertTrue(left>.5f&&left<first[0]-.1f);
            glNamedBufferSubData(params,76,new float[]{0});
            assertEquals(1f,directAt(4,4)[0],.001f,"no registered source: preserve unrelated light");
        });
    }
    @Test void grazingAndBackFacesDoNotAcquireAnExtraSkyShadow(){
        withWorld((depth,params)->{
            texture("ReceiverMotionSampler",9,0,1023,0,15);
            assertEquals(1f,directAt(4,4)[0],1e-4f,"sun parallel to wall");
            texture("ReceiverMotionSampler",9,0,767,0,15);
            assertEquals(1f,directAt(4,6)[0],1e-4f,"underside facing away from sun");
            assertEquals(.5f,directAt(4,2)[0],1e-4f,"top still receives shadow");
        });
    }
    @Test void allReceiversUseTheSameContinuousGeometryQuery(){
        withWorld((depth,params)->{
            glClearTexSubImage(depth,0,0,0,1,16,16,1,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{0});
            for(int code:new int[]{767,1023,-767,-1279,-1535,-1791,1791}){
                texture("ReceiverMotionSampler",9,code<0?.28f:0,code,0,15);
                int frame=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
                glNamedBufferSubData(frame,208,new float[]{.6f,.8f,-.2f,.5f});
                for(int i=0;i<=8;i++){
                    glNamedBufferSubData(params,44,new float[]{i/8f});
                    float[] pixel=directAt(3,3);
                    assertEquals(40f,pixel[3]);assertEquals(.5f+i/16f,pixel[0],1e-4f,"face "+code+" step "+i);
                }
            }
        });
    }
    @Test void worldLatticeSurvivesNegativeAndLongRangeRebasing(){
        for(int x:new int[]{-29999968,-96,0,192,29999936})for(int k:new int[]{-1200,-1,0,711}){
            var a=new DirectionalCasterField.Page();var b=new DirectionalCasterField.Page();
            a.set(k,x,96,16);b.set(k,x+32,128,16);
            double delta=16.*(32.*a.sy-32.*a.sx+a.phase-b.phase);
            assertEquals(Math.rint(delta),delta,1e-5);
            double angle=(k+.3)*DirectionalCasterField.STEP;
            assertEquals(k,DirectionalCasterField.lower(Math.sin(angle),Math.cos(angle)));
        }
    }

    @Test void casterMembershipDoesNotMoveWhenOnlyTheCameraMoves(){
        var mask=new FeatureShadowMask();
        var words=java.nio.ByteBuffer.allocate(FeatureShadowMask.BYTES).order(java.nio.ByteOrder.nativeOrder());
        for(int i=0;i<=16;i++){
            float shift=i/16f;
            mask.begin(shift,0,0,0,1,0,0);
            mask.add(new double[]{.1,1,-.3,.2,2,-.2});
            words.clear();mask.writeTo(words,false);
            // Same light-space address as the caster, independent of view origin.
            int cell=(int)Math.floor(.8-shift+(words.getFloat(12)-1));
            int word=words.getInt(32+4*((cell&255)>>5));
            assertNotEquals(0,word&(1<<(cell&31)),"phase "+shift);
        }
    }

    @Test void projectedGeometrySeparatesTwoReceiversInOneCell(){
        var field=new FeatureProjection();
        field.begin(0,0,0,0,1,0);
        float[] positions={0,2,0,1,2,0,0,2,-1};
        var mesh=new FeatureVertices(positions,new float[]{0,0,1,0,0,1},new float[6],new float[9],
                new int[]{-1,-1,-1},new int[]{0,1,2});
        var material=new FeatureGeometry.Material(null,true,false);
        field.add(mesh,top.ceroxe.rt.renderer.api.AffineTransform.identity(),material,null,
                new byte[]{0,0,0,-1,0,0,0,0},2,1);
        assertTrue(field.covers(.25,.25,1),"opaque triangle interior");
        assertFalse(field.covers(.6,.25,1),"transparent texel");
        assertFalse(field.covers(.35,.85,1),"empty part of the same cell");
        assertFalse(field.covers(.25,.25,3),"receiver in front of the caster");
        field.begin(0,0,0,0,1,0);
        assertFalse(field.covers(.25,.25,1),"no stale geometry after departure");
    }

    @Test void recordedPartialCellsRespectTheOwnerColumnAndShadowPolarity(){
        withReceiver(true,9,()->{
            reviewCamera();
            int depth=plane("DepthSampler",2560,1494,.0011407788f,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,0,1);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,1);
            int packets=plane("PenumbraSampler",640,374,0,0,0,0);
            for(String name:new String[]{"IndirectSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            // Dolly 53: left column, top tap on the wall. Only the right column has a link.
            put(planes,268,199,-.008080233f,-.000040359864f,-.00016012315f,.0011429871f);
            put(planes,269,199,0,-.0021618512f,.00099173666f,.0011362454f);
            put(planes,268,200,0,-.0021618516f,.00099173677f,.0011478064f);
            put(planes,269,200,0,-.0021618512f,.00099173666f,.0011478062f);
            put(packets,269,199,1.5f,.01499176f,0,127);
            put(packets,268,200,-1,0,0,0);
            put(packets,269,200,-1.5f,0,510,510);
            put(gain,268,200,.47045898f,.47045898f,.47045898f,.5019531f);
            put(gain,269,200,.47705078f,.47705078f,.47705078f,.5019531f);
            glScissor(1075,695,1,1);float[] left=directAt(1075,695);
            // Dolly 88: the first seven bits are dark. Zero lit coverage must select q, not s.
            int buffer=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame"));
            glNamedBufferSubData(buffer,19*4,new float[]{199});
            glNamedBufferSubData(buffer,28*4,new float[]{.65028852f,.23246989f,.57433861f});
            put(depth,1404,840,.00072114187f,0,0,0);
            for(int x=350;x<=351;x++)for(int y=163;y<=164;y++)
                put(planes,x,y,0,-.0021618512f,.00099173666f,y==163?.00072006f:.00073162f);
            put(gain,350,163,.60498047f,.60498047f,.60498047f,0);
            put(gain,351,163,.50878906f,.50878906f,.50878906f,1);
            put(packets,351,163,-1.5f,.23327637f,0,384);
            put(packets,350,164,1,0,0,0);
            put(packets,351,164,1.5f,.78710938f,3,0);
            glScissor(1404,840,1,1);float[] right=directAt(1404,840);
            assertAll(()->assertEquals(0,left[3]),()->assertEquals(26,right[3]),
                      ()->assertEquals(.66661375f,left[0],.0002f,"keep the same-plane fallback outside the measured column"),
                      ()->assertEquals(.50878906f,right[0],.0002f,"dark owner supplies the dark endpoint"));
        });
    }

    @Test void diskReachesPreviousCellOnlyAlongAnUnbrokenContour(){
        withReceiver(false,32,()->{
            texture("ReceiverPlaneSampler",8,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",32,0,1023,0,0);
            texture("IndirectSampler",8,0,0,0,0);
            int gain=texture("InSampler",8,.4f,.4f,.4f,1);
            int packets=texture("PenumbraSampler",8,-1,0,0,0);
            for(int x=0;x<=5;x++){
                put(gain,x,4,1,1,1,1);
                put(packets,x,4,1,0,0,0);
                put(packets,x,3,-1.5f,x==0?.74f:0,0,x==0?508:510);
            }
            // Display centre (19.5,13.5) lies 3/16 grid cells inside the shadow.
            float[] lit=directAt(19,18);
            assertEquals(14,lit[3]);
            float t=-.1875f/(.70f*.74f);
            assertEquals(.4f+.6f*(.5f+t*(.63661977f-.13661977f*t*t)),lit[0],1e-4f);
            put(packets,2,3,-1,0,0,0);
            assertEquals(.4f,directAt(19,18)[0],1e-5f,"a disconnected blocker cannot supply a radius");
        });
    }

    private static void dollyCamera(double x,double y,double z){
            float[] frame={
                1.3629959f,0,0,0,0,.7954358f,0,0,0,0,0,19.999512f,0,0,-1,.00048828125f,
                .94380087f,-.123277895f,.30666342f,180,0,.92783624f,.37298775f,114,
                -.33051458f,-.35202616f,.87569267f,184,.217f,.76461989f,.532f,1,
                .69244587f,-.15498157f,7.487083e-6f,-.30666342f,0,1.16645014f,9.106368e-6f,-.37298775f,
                -.24249125f,-.4425576f,2.137974e-5f,-.87569267f,0,0,.0500012226f,0,0,0,0,0};
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            frame[19]=(float)Math.floor(x);frame[23]=(float)Math.floor(y);frame[27]=(float)Math.floor(z);
            frame[28]=(float)(x-Math.floor(x));frame[29]=(float)(y-Math.floor(y));frame[30]=(float)(z-Math.floor(z));
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),0,frame);
    }

    @Test void movingPastAProjectedLampEdgeAndSparseSurfaces(){
        withReceiver(true,9,()->{
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);
            var lights=new top.ceroxe.mcvulkanrt.lighting.BlockLightIndex();
            lights.set(162,110,137,15,0xffffff|top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SOLID_EMITTER);
            int table=plane("EmitterCellSampler",16,1,0,0,0,0);
            glTextureSubImage2D(table,0,0,0,16,1,GL_RGBA,GL_FLOAT,EmitterCells.pack(lights));
            dollyCamera(179.80300463,114.26108638,183.3498148);
            put(depth,1243,1024,.00101862208f,0,0,0);put(depth,1240,1024,.00101748307f,0,0,0);
            put(planes,310,117,.0004859794f,.0003020736f,.0009202646f,.0010181051f);
            put(planes,310,118,.0004859794f,.0003020736f,.0009202646f,.0010164897f);
            put(planes,309,117,.0004859794f,.0003020736f,.0009202646f,.0010165863f);
            put(planes,309,118,.0004859794f,.0003020736f,.0009202647f,.0010149712f);
            put(gain,310,117,1.028f,1.158f,.981f,1);put(gain,310,118,.145f,.157f,.19f,1);
            put(gain,309,117,.999f,1.123f,.934f,1);put(gain,309,118,.992f,1.12f,.933f,1);
            glScissor(1240,1024,4,1);
            float lit=directAt(1240,1024)[0],shade=directAt(1243,1024)[0];
            dollyCamera(177.04303551,110.90419634,175.46858015);
            put(depth,1133,925,.00073748385f,0,0,0);put(motion,1133,925,0,767,0,0);
            put(planes,283,142,.0003852505f,.0002394629f,.0007244612f,.000737503f);
            put(gain,283,142,.977f,.98f,.988f,1);
            for(int q=281;q<=284;q++){
                put(planes,q,146,0,-.0026540621f,.0013168955f,.0007420853f);
                put(gain,q,146,.444f,.445f,.445f,1);
            }
            glScissor(1133,925,1,1);float rock=directAt(1133,925)[0];
            dollyCamera(177.13503448,111.01609267,175.73128797);
            put(depth,1279,842,.00116856419f,0,0,0);put(motion,1279,842,0,-1525,0,0);
            put(planes,319,162,-.0008074042f,.0003651824f,.0011176257f,.001166732f);
            put(planes,319,163,-.0008074043f,.0003651824f,.0011176259f,.0011647793f);
            put(gain,319,162,.274f,.288f,.332f,0);put(gain,319,163,.16f,.185f,.267f,0);
            glScissor(1279,842,1,1);float grass=directAt(1279,842)[0];
            System.out.println("DOLLY_ROUTE lit="+lit+" shade="+shade+" rock="+rock+" grass="+grass);
            assertAll(()->assertEquals(1.018f,lit,.05f),()->assertEquals(.144f,shade,.035f),
                    ()->assertEquals(.469f,rock,.05f),()->assertEquals(.161f,grass,.08f));
        });
    }

    @Test void coplanarStemKeepsTheBrightAndDarkRowsOnTheirOwnBlocks(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1327,1012,1,2);
            // Two adjacent display centres on opposite sides of y=106. Both
            // coarse rows pass the same depth/normal test on the vertical face.
            put(depth,1327,1013,.00119920272846f,0,0,0);
            put(depth,1327,1012,.00119874055963f,0,0,0);
            float[] z={.001200003317f,.001201739302f,.001198156853f,.001199892722f,.00119631039f};
            for(int k=0;k<z.length;k++)put(planes,331+k%2,119+k/2,.00055550056f,.00034528636f,.00105540454f,z[k]);
            put(planes,332,121,.00056954642f,.00035401696f,.00108270789f,.00122895639f);
            put(gain,331,119,.80078f,.86572f,.73730f,1);put(gain,332,119,.79102f,.85400f,.72363f,1);
            put(gain,331,120,.12402f,.14160f,.19275f,1);put(gain,332,120,.12238f,.13940f,.18884f,1);
            put(gain,331,121,.12695f,.14514f,.19934f,1);put(gain,332,121,.12878f,.14795f,.20471f,1);
            float bright=directAt(1327,1013)[0],dark=directAt(1327,1012)[0];
            // A diagonal crossing inside the same footprint is not a row boundary.
            put(gain,332,119,.12238f,.13940f,.18884f,1);
            float diagonal=directAt(1327,1013)[0];
            assertAll(()->assertEquals(.789f,bright,.025f,"upper stem face"),
                    ()->assertEquals(.124f,dark,.015f,"lower stem face"),
                    ()->assertEquals(.214f,diagonal,.003f,"keep the diagonal interpolation"));
        });
    }

    @Test void aPartialStemRowNeedsTwoInteriorWitnesses(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1312,1012,22,2);
            put(depth,1312,1013,.001192693366f,0,0,0);put(depth,1333,1012,.001201344305f,0,0,0);
            // One column misses at the left silhouette; at the right a ledge
            // hides both lower taps and the adjacent lit face stays visible.
            put(planes,327,119,.002371036f,.00024838743f,.00075237104f,.00089760078f);
            put(planes,327,120,.002371036f,.0002483874f,.00075237098f,.00089627237f);
            put(planes,328,119,.00055550056f,.00034528636f,.00105540454f,.00119479548f);
            put(planes,328,120,.00055550056f,.00034528636f,.00105540454f,.00119294901f);
            put(gain,328,119,.83008f,.89844f,.78906f,1);put(gain,328,120,.13000f,.14844f,.20752f,1);
            put(planes,332,120,.0005555005f,.00034528633f,.00105540454f,.00119989272f);
            put(planes,333,120,.00055550056f,.00034528636f,.00105540454f,.00120162871f);
            put(planes,332,121,.00056954642f,.00035401696f,.00108270789f,.00122895639f);
            put(planes,333,121,.00056954654f,.00035401701f,.00108270801f,.00123073638f);
            put(gain,332,120,.12299f,.13940f,.19031f,1);put(gain,333,120,.76953f,.82422f,.70605f,1);
            float[] z={.00119826745f,.00120000332f,.00119642098f,.00119815685f};
            for(int k=0;k<4;k++)put(planes,330+k%2,119+k/2,.00055550056f,.00034528636f,.00105540454f,z[k]);
            put(gain,330,119,.80957f,.87305f,.75781f,1);put(gain,331,119,.79980f,.86084f,.74365f,1);
            put(gain,330,120,.12634f,.14380f,.19849f,1);put(gain,331,120,.12469f,.14160f,.19434f,1);
            float left=directAt(1312,1013)[0],right=directAt(1333,1012)[0];
            put(planes,330,120,0,0,0,0);
            float missing=directAt(1312,1013)[0];
            assertAll(()->assertEquals(.830f,left,.035f,"lit left rim"),
                    ()->assertEquals(.123f,right,.015f,"shadow below right ledge"),
                    ()->assertEquals(.280f,missing,.006f,"one column cannot establish the boundary"));
        });
    }

    @Test void foregroundTopPacketDoesNotVetoTheHiddenVerticalRow(){
        withReceiver(true,9,()->{
            dollyCamera(176.62904014,110.40066283,174.28639495);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int packet=plane("PenumbraSampler",640,374,0,0,0,0);
            for(String name:new String[]{"IndirectSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1331,1014,1,1);
            put(depth,1331,1014,.00120939431f,0,0,0);
            // Frame 78: the lower right pair lands on the top of a protruding block.
            float[] z={.00120624085f,.00120798789f,.00120973517f,.00121148268f,.00120438240f,.00120612932f};
            for(int k=0;k<6;k++)put(planes,330+k%4,119+k/4,.000559123f,.000347538f,.0010624462f,z[k]);
            for(int x=332;x<=333;x++){
                put(planes,x,120,0,-.008385691f,.004213547f,.0012314697f);
                put(packet,x,120,-1,0,0,0);
            }
            put(gain,330,119,.80615f,.87305f,.75244f,1);put(gain,331,119,.79639f,.86084f,.73730f,1);
            put(gain,332,119,.78711f,.84912f,.72266f,1);put(gain,333,119,.77930f,.83936f,.71045f,1);
            put(gain,330,120,.12793f,.14575f,.20166f,1);put(gain,331,120,.12622f,.14355f,.19714f,1);
            put(gain,332,120,.11774f,.13257f,.17627f,1);put(gain,333,120,.11584f,.12988f,.17114f,1);
            float ledge=directAt(1331,1014)[0];
            put(packet,332,120,0,0,0,0);
            float control=directAt(1331,1014)[0];
            put(packet,332,119,-1,0,0,0);
            float owned=directAt(1331,1014)[0];
            assertAll(()->assertEquals(.127f,control,.003f),()->assertEquals(control,ledge,.001f,"foreign top packet"),
                    ()->assertEquals(.784f,owned,.003f,"keep actual wall evidence"));
        });
    }

    @Test void pointOpaqueForegroundThroughAFilteredGrassGap(){
        withReceiver(true,9,()->{
            dollyCamera(179.11301235,113.42186387,181.37950614);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1298,833,2,1);
            put(depth,1299,833,.001008716878f,0,0,0);put(motion,1299,833,0,-1243,0,0);
            put(depth,1298,833,.001075506443f,0,0,0);put(motion,1298,833,0,-1462,0,0);
            put(planes,323,164,-.000711720146f,.000321905274f,.000982284662f,.001013232046f);
            put(gain,323,164,.1817627f,.20861816f,.29614258f,0);
            put(planes,324,165,.00310537545f,.000325316127f,.000992951449f,.001074023545f);
            put(gain,324,165,1.23046875f,1.05664062f,.72705078f,.25097656f);
            float clear=directAt(1299,833)[0],front=directAt(1298,833)[0];
            put(motion,1298,833,2,-1462,0,0);
            float masked=directAt(1299,833)[0],still=directAt(1298,833)[0];
            put(planes,324,165,0,0,0,0);
            float missing=directAt(1299,833)[0];
            assertAll(()->assertEquals(1.f,masked,.001f,"point ray hits foreground, filtered raster sees through"),
                    ()->assertEquals(.18176f,clear,.002f),()->assertEquals(.18176f,missing,.002f),
                    ()->assertEquals(front,still,.001f,"coverage is not wind"));
        });
    }

    @Test void crossedGrassNeedsCorroborationBeforeReplacingAnOccludedTap(){
        withReceiver(true,9,()->{
            dollyCamera(177.77902727,111.79936701,177.57024272);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,0,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1309,832,1,1);
            put(depth,1309,832,.00128737965f,0,0,0);put(motion,1309,832,0,-1279,0,0);
            float a=-.000908960414f,b=.000411115412f,c=.001261272817f;
            put(planes,326,168,a,b,c,.001283481368f);
            put(gain,326,168,.18347168f,.203125f,.27368164f,0);
            float[] front={.00128551526f,.00128837547f,.00128602877f,.00128888874f};
            for(int k=0;k<front.length;k++){
                put(depth,1305+k%2,820+k/2,front[k],0,0,0);
                put(motion,1305+k%2,820+k/2,0,-1535,0,0);
            }
            put(planes,323,167,a,b,c,.001294201473f);
            put(gain,323,167,1.19433594f,1.01757813f,.56884766f,.25097656f);
            float alone=directAt(1309,832)[0];
            put(planes,323,169,a,b,c,.00128980f);
            put(planes,324,169,a,b,c,.001286964049f);
            put(planes,325,169,a,b,c,.001284123398f);
            put(gain,323,169,1.15918f,.987305f,.560547f,.25097656f);
            put(gain,324,169,1.15723f,.984863f,.560059f,.25097656f);
            put(gain,325,169,.18347168f,.203125f,.27368164f,.25097656f);
            float mixed=directAt(1309,832)[0];
            put(gain,325,169,1.15430f,.982910f,.559082f,.25097656f);
            float hidden=directAt(1309,832)[0];
            put(depth,1305,820,a*(1305.5f/1280f-1f)+b*(820.5f/747f-1f)+c,0,0,0);
            put(motion,1305,820,0,-1279,0,0);
            float visible=directAt(1309,832)[0];
            assertAll(()->assertEquals(1.169f,hidden,.005f,"crossing hides unresolved tap"),
                    ()->assertEquals(.18347f,alone,.002f),()->assertEquals(.18347f,mixed,.002f),
                    ()->assertEquals(.18347f,visible,.002f));
        });
    }

    @Test void movingAcrossThePenumbraOfAnIsolatedTorchPost(){
        withReceiver(true,9,()->{
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            plane("PenumbraSampler",640,374,-1,0,0,0);
            plane("ReconstructionSampler",640,374,0,0,0,0);
            int table=plane("EmitterCellSampler",16,1,0,0,0,0);
            int slot=top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.hash(167,103,161)&15;
            put(table,slot,0,167,103,161,2);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1058,624,3,2);
            put(depth,1060,625,.002779413713f,0,0,0);put(depth,1058,624,.002803021576f,0,0,0);
            dollyCamera(176.95103654,110.7923,175.20587233);
            float[] first={.00273641525f,.00275885989f,.00278130453f,.00280374894f};
            for(int y=215;y<=218;y++)for(int x=263;x<=266;x++){
                if((x==263&&y==215)||(x==266&&y==218))continue;
                put(planes,x,y,0,-.004197151866f,.002096742159f,first[y-215]);
                if(y==218||(x==266&&y==217))put(gain,x,y,1.09961f,.90088f,.42920f,1);
                else put(gain,x,y,.10907f,.12054f,.15283f,1);
            }
            float a=directAt(1060,625)[0];
            dollyCamera(176.90503705,110.73635183,175.07451842);
            float[] second={.00277668377f,.00279927230f,.00282186037f};
            for(int y=216;y<=218;y++)for(int x=263;x<=266;x++){
                if(x==266&&y==218)continue;
                put(planes,x,y,0,-.004224029835f,.002110325964f,second[y-216]);
                if(y==218||(y==217&&x>=265))put(gain,x,y,1.09961f,.90088f,.42920f,1);
                else put(gain,x,y,.10907f,.12054f,.15283f,1);
            }
            float b=directAt(1058,624)[0];
            put(table,slot,0,0,0,0,0);
            float unmarked=directAt(1058,624)[0];
            put(table,slot,0,167,103,161,2);
            glClearTexImage(gain,0,GL_RGBA,GL_FLOAT,new float[]{.10907f,.12054f,.15283f,1});
            float noLight=directAt(1058,624)[0];
            assertAll(()->assertEquals(.258f,a,.17f),()->assertEquals(.230f,b,.17f),
                    ()->assertEquals(a,b,.05f,"same shadow across coarse cell change"),
                    ()->assertEquals(.377f,unmarked,.003f),()->assertEquals(.10907f,noLight,.001f));
        });
    }

    @Test void postPenumbraSurvivesAnAnchorBeyondTheBase(){
        withReceiver(true,9,()->{
            dollyCamera(176.90503705,110.73635183,175.07451842);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            plane("ReceiverMotionSampler",2560,1494,0,767,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            plane("IndirectSampler",640,374,0,0,0,0);
            int packets=plane("PenumbraSampler",640,374,-1,0,0,0);
            plane("ReconstructionSampler",640,374,0,0,0,0);
            int table=plane("EmitterCellSampler",16,1,0,0,0,0);
            int slot=top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.hash(167,103,161)&15;
            put(table,slot,0,167,103,161,2);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1070,643,1,1);
            put(depth,1070,643,.0026955858f,0,0,0);
            // Frame 72: the anchor at (267,212) is below the cobble top.
            for(int x=266;x<=269;x++){
                put(planes,x,212,0,-.003995367f,.001994764f,.002539587f);
                for(int y=213;y<=214;y++){
                    put(planes,x,y,0,-.00422403f,.002110326f,y==213?.002708918f:.002731507f);
                    if(x>=268+y-213)put(gain,x,y,1.098633f,.905762f,.434326f,1);
                    else put(gain,x,y,.108582f,.120544f,.152832f,1);
                }
            }
            put(planes,266,212,0,-.004224029f,.0021103255f,.0026863294f);
            put(gain,266,212,1.098633f,.905762f,.434326f,1);
            float beyond=directAt(1070,643)[0];
            put(packets,267,212,0,0,0,0);
            float wall=directAt(1070,643)[0];
            put(packets,267,213,0,0,0,0);
            float conflicting=directAt(1070,643)[0];
            assertAll(()->assertEquals(1.05273f,beyond,.05f,"post edge next to a drop"),
                    ()->assertEquals(1.05273f,wall,.05f,"foreign wall packet"),
                    ()->assertEquals(.23234f,conflicting,.001f,"reject inconsistent same-face packet"));
        });
    }

    @Test void aGrazingShelfKeepsTheLanternShadowAndItsLitRim(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            int table=plane("EmitterCellSampler",16,1,0,0,0,0);
            int slot=top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.hash(166,106,132)&15;
            put(table,slot,0,166,106,132,3);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1340,1009,10,3);
            put(depth,1340,1011,.00121285475f,0,0,0);put(motion,1340,1011,0,767,0,0);
            put(depth,1349,1009,.00123474596f,0,0,0);put(motion,1349,1009,0,767,0,0);
            put(depth,1345,1024,.00121209957f,0,0,0);put(depth,1345,1018,.00120932609f,0,0,0);
            // The entire upper surface misses the grid. Only the right side
            // of this block supplies both lit and shadowed rays in frame 76.
            put(planes,337,122,-.00599955f,.00045733468f,.001405815f,.0012354584f);
            put(planes,338,121,-.00599955f,.00045733468f,.001405815f,.0012191550f);
            put(planes,338,122,-.00599955f,.00045733459f,.001405815f,.0012167092f);
            put(gain,337,122,1.10254f,.81396f,.45947f,1);put(gain,338,121,1.08398f,.80469f,.42090f,1);
            put(gain,338,122,.10535f,.11609f,.14380f,1);
            float dark=directAt(1340,1011)[0],bright=directAt(1349,1009)[0];
            put(table,slot,0,0,0,0,0);
            float removed=directAt(1340,1011)[0];
            put(table,slot,0,166,106,132,3);put(depth,1345,1024,.00127f,0,0,0);
            float hidden=directAt(1340,1011)[0];
            assertAll(()->assertEquals(.14966f,dark,.05f),()->assertEquals(1.09961f,bright,.05f),
                    ()->assertEquals(1f,removed,1.e-5f),()->assertEquals(1f,hidden,1.e-5f));
        });
    }

    @Test void aMissingTopSampleUsesOnlyTheVisibleRecessWall(){
        withReceiver(true,9,()->{
            dollyCamera(176.72103911,110.51255916,174.54910277);
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler","ReconstructionSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1347,1011,1,1);
            // Route frame 76: every coarse ray missed the stem's narrow top.
            // The rear wall is dark above the seam, but the bottom row mixes gains.
            put(depth,1347,1011,.0012128582f,0,0,0);put(motion,1347,1011,0,767,0,0);
            put(depth,1348,1015,.0012092416f,0,0,0);put(depth,1348,1020,.0012115528f,0,0,0);
            float[] z={.001210529474f,.001212265342f,.00120868301f,.001210418995f,.001206836663f,.001208572648f};
            for(int k=0;k<z.length;k++){
                int x=336+k%2,y=118+k/2;
                put(planes,x,y,.0005555005628f,.0003452863602f,.001055404544f,z[k]);
                if(k==4)put(gain,x,y,.6025391f,.6342773f,.5283203f,1);
                else if(k%2==0)put(gain,x,y,.11346436f,.1262207f,.1628418f,1);
                else put(gain,x,y,.11083984f,.1227417f,.15625f,1);
            }
            assertEquals(.107f,directAt(1347,1011)[0],.012f,"unoccluded wall supports the missing top sample");
            put(depth,1348,1015,.00127f,0,0,0);
            assertEquals(1f,directAt(1347,1011)[0],1e-5f,"a foreground hit hides the wall foot");
        });
    }

    @Test void untaggedLampAndMushroomKeepTheirOwnLightAtQuarterScale(){
        withReceiver(true,9,()->{
            // Dolly frame 935: the last lamp pixel and the first mushroom pixel
            // share a plane and a fitted edge. The contour attachment has no tag.
            dollyCamera(180.217,114.76461989,184.532);
            int slot=DisplayShaderLayout.BLOCKS.indexOf("OpticalFrame");
            int depth=plane("DepthSampler",2560,1494,0,0,0,0);
            int motion=plane("ReceiverMotionSampler",2560,1494,0,1023,0,0);
            int planes=plane("ReceiverPlaneSampler",640,374,0,0,0,0);
            int gain=plane("InSampler",640,374,1,1,1,0);
            int lines=plane("ReconstructionSampler",640,374,0,0,0,0);
            var lights=new top.ceroxe.mcvulkanrt.lighting.BlockLightIndex();
            lights.set(162,110,137,15,0xffffff|top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SOLID_EMITTER);
            var cells=EmitterCells.pack(lights);
            int table=plane("EmitterCellSampler",16,1,0,0,0,0);
            glTextureSubImage2D(table,0,0,0,16,1,GL_RGBA,GL_FLOAT,cells);
            for(String name:new String[]{"IndirectSampler","PenumbraSampler"})plane(name,640,374,0,0,0,0);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,plane(null,2560,1494,0,0,0,0),0);
            glViewport(0,0,2560,1494);glEnable(GL_SCISSOR_TEST);glScissor(1257,1023,1,2);
            put(depth,1257,1024,.00101983326f,0,0,0);
            put(depth,1257,1023,.00101943046f,0,0,0);
            float[] z={.00101856166f,.00102007412f,.00101695245f,.00101846538f};
            for(int k=0;k<4;k++)put(planes,313+k%2,117+k/2,.0004840766f,.0003008909f,.000916566f,z[k]);
            for(int x=313;x<=314;x++)put(gain,x,117,.98730469f,1,.86328125f,1);
            put(gain,313,118,.10650635f,.11358643f,.13049316f,1);
            put(gain,314,118,.10180664f,.10760498f,.12109375f,1);
            put(lines,313,117,-.00412369f,-.99951172f,.5078125f,.00101757f);
            put(lines,313,118,-.00412369f,-.99951172f,-.49194336f,.00101662f);
            float lamp=directAt(1257,1024)[0],cap=directAt(1257,1023)[0];
            System.out.println("DOLLY_BOUNDARY lamp="+lamp+" cap="+cap);
            // A cast shadow crosses a cobblestone/tuff boundary next to the path.
            put(motion,1129,669,0,767,0,0);put(depth,1129,669,.00173658086f,0,0,0);
            for(int x=281;x<=282;x++){
                put(planes,x,205,0,-.002891007f,.001436643f,.001722652f);
                put(planes,x,206,0,-.002891007f,.001436643f,.001738111f);
                put(gain,x,205,.10760498f,.118774414f,.1508789f,1);
                put(gain,x,206,1.1025391f,.90283203f,.43798828f,1);
            }
            glScissor(1129,669,1,1);
            float road=directAt(1129,669)[0];
            // A thin rod has one low-weight sample on its own face, not a white hole.
            put(depth,1411,996,.00151568081f,0,0,0);
            put(planes,352,125,.0006832088f,.0004246668f,.0013036523f,.0015127038f);
            put(gain,352,125,1,.93310547f,.7060547f,1);
            glScissor(1411,996,1,1);
            float rod=directAt(1411,996)[2];
            put(depth,1161,921,.00061259622f,0,0,0);put(motion,1161,921,0,511,0,0);
            for(int x=290;x<=291;x++){
                put(planes,x,143,0,-.0023408507f,.0011586046f,.0006140753f);
                put(gain,x,143,.451f,.451f,.451f,1);
            }
            glScissor(1161,921,1,1);
            float carpet=directAt(1161,921)[0];
            // The perpendicular wall also passes the depth test at the rim.
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.17100051f,.70867172f,.40064609f});
            put(depth,1381,983,.00103052054f,0,0,0);
            put(planes,344,127,.0004752055f,.0002953768f,.0008993216f,.001029688f);
            put(planes,345,127,-.0057578892f,.0004389133f,.0013482055f,.0010290281f);
            put(gain,344,127,.10900879f,.119262695f,.1472168f,1);
            put(gain,345,127,.9921875f,1.1416016f,.9589844f,1);
            glScissor(1381,983,1,1);
            float rim=directAt(1381,983)[0];
            // A button rises above the top of the wood. The nearest top-face
            // sample is outside its shadow, unlike the two button contacts.
            put(depth,1371,916,.00150739471f,0,0,0);put(motion,1371,916,0,767,0,0);
            put(planes,342,144,.0007102748f,.0004414905f,.0013562652f,.0015065451f);
            put(planes,343,144,.0007102748f,.0004414905f,.0013562652f,.0015087647f);
            put(planes,341,144,0,-.0055007315f,.002755545f,.001505379f);
            put(gain,342,144,.13977051f,.1607666f,.22729492f,1);
            put(gain,343,144,.13684082f,.15698242f,.22070312f,1);
            put(gain,341,144,1.0996094f,1.0625f,.9848633f,1);
            glScissor(1371,916,1,1);
            float button=directAt(1371,916)[0];
            put(depth,1185,978,.00080389885f,0,0,0);put(motion,1185,978,0,767,0,0);
            put(planes,296,128,.0003993757f,.0002482428f,.0007519186f,.0008002483f);
            put(planes,297,128,.0003993758f,.0002482428f,.0007519188f,.0008014965f);
            put(planes,297,129,0,-.0042374553f,.0021171109f,.0008141502f);
            put(gain,297,129,.631f,.633f,.594f,1);
            glScissor(1185,978,1,1);
            float shelf=directAt(1185,978)[0];
            System.out.println("DOLLY_DISTANT carpet="+carpet+" shelf="+shelf);
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.12500103f,.65272355f,.26929218f});
            put(depth,1172,1000,.00077609805f,0,0,0);
            put(planes,293,123,0,-.0048221545f,.0024126063f,.0007751366f);
            put(planes,293,124,0,-.0048221536f,.0024126056f,.0008009233f);
            put(gain,293,123,.59277344f,.57373047f,.54345703f,1);
            put(gain,293,124,.4951172f,.49780273f,.48950195f,1);
            glScissor(1172,1000,1,1);
            float distant=directAt(1172,1000)[0];
            put(depth,1269,1047,.0010172223f,0,0,0);put(motion,1269,1047,0,767,0,0);
            put(planes,317,111,.0004765261f,.0002961977f,.0009018888f,.0010177537f);
            put(planes,317,110,.0004765261f,.0002961977f,.0009018887f,.0010193376f);
            put(gain,317,111,.10919189f,.12072754f,.15307617f,1);
            put(gain,317,110,.1105957f,.12261963f,.15649414f,1);
            glScissor(1269,1047,1,1);
            float joint=directAt(1269,1047)[0];
            System.out.println("DOLLY_RIM front="+rim+" rear="+distant+" rodBlue="+rod);
            // Frame 939: the shadow on terracotta is inside, not at, the block boundary.
            glNamedBufferSubData(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,slot),112,new float[]{.03300206f,.54082722f,.00658436f});
            put(depth,1307,1072,.00104714814f,0,0,0);
            put(planes,326,105,.000479189f,.000297853f,.000907065f,.001046612f);
            put(planes,327,105,.000479189f,.000297853f,.000907065f,.001048109f);
            put(gain,326,105,1.0048828f,1.1464844f,.984375f,1);
            put(gain,327,105,.111816406f,.125f,.16357422f,1);
            put(lines,327,105,-.9995117f,.001443863f,-.5f,.001048088f);
            glScissor(1307,1072,1,1);
            float wall=directAt(1307,1072)[0];
            put(depth,1240,1071,.00100640301f,0,0,0);put(motion,1240,1071,0,767,0,0);
            put(planes,310,105,.0004692075f,.0002916486f,.0008876624f,.0010008417f);
            put(planes,311,105,.0004692075f,.0002916486f,.0008876624f,.001002308f);
            put(gain,310,105,.18457031f,.20666504f,.26953125f,1);
            put(gain,311,105,.18041992f,.20239258f,.26513672f,1);
            glScissor(1240,1071,1,1);
            float ledge=directAt(1240,1071)[0];
            System.out.println("DOLLY_CONTACT button="+button+" joint="+joint+" ledge="+ledge);
            System.out.println("DOLLY_CAST road="+road+" wall="+wall);
            // Pixel-aligned reference at the identical pose. Allow variation within each face.
            assertAll(()->assertEquals(.981934f,lamp,.025f,"lamp must remain lit"),
                    ()->assertEquals(1.f,carpet,.025f,"carpet rim must not inherit ground shade"),
                    ()->assertEquals(.539f,shelf,.11f,"top gain already measured on same plane"),
                    ()->assertEquals(.13574f,button,.025f,"button contact"),
                    ()->assertEquals(.110f,joint,.025f,"concave corner"),
                    ()->assertEquals(.1705f,ledge,.025f,"missing ledge"),
                    ()->assertEquals(.115f,rim,.025f,"red cap side must not illuminate front"),
                    ()->assertEquals(.991f,distant,.025f,"brown cap top must not shadow front"),
                    ()->assertEquals(.706f,rod,.025f,"rod must keep its measured blue channel"),
                    ()->assertEquals(1.0996094f,road,.11f,"cast shadow must cross the road joint"),
                    ()->assertEquals(1.0048828f,wall,.025f,"don't snap a shadow to the terracotta joint"),
                    ()->assertEquals(.10321f,cap,.025f,"neighbouring mushroom must remain in shadow"));
        });
    }

    @Test void coplanarEmitterDoesNotLightTheAdjacentReceiver(){
        withReceiver(true,16,()->{
            texture("ReceiverPlaneSampler",4,0,0,.02f,.02f);
            texture("ReceiverMotionSampler",16,0,1023,0,0);
            texture("IndirectSampler",4,0,0,0,0);
            int gain=texture("InSampler",4,.1f,.1f,.1f,1);
            int packets=texture("PenumbraSampler",4,0,0,0,0);
            int lines=texture("ReconstructionSampler",4,0,0,0,0);
            for(int x=1;x<=2;x++){
                glTextureSubImage2D(gain,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
                glTextureSubImage2D(packets,0,x,1,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-7,x==1?.25f:-.25f,.25f});
            }
            float inside=direct(8),outside=direct(6);
            // Two perpendicular fits meet near the corner of the luminous face.
            glTextureSubImage2D(lines,0,1,1,1,1,GL_RGBA,GL_FLOAT,new float[]{1,0,.5f,.02f});
            glTextureSubImage2D(lines,0,2,1,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-1,.5f,.02f});
            float corner=direct(6);
            glClearTexImage(packets,0,GL_RGBA,GL_FLOAT,new float[4]);
            glClearTexImage(lines,0,GL_RGBA,GL_FLOAT,new float[4]);
            glTextureSubImage2D(gain,0,1,0,1,1,GL_RGBA,GL_FLOAT,new float[]{.1f,.1f,.1f,1});
            glTextureSubImage2D(gain,0,3,0,1,1,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            float ordinary=direct(6);
            glTextureSubImage2D(packets,0,3,0,1,1,GL_RGBA,GL_FLOAT,new float[]{0,-7,.25f,.25f});
            float emitterInOuterRing=direct(6);
            assertEquals(.2125f,ordinary,1e-5,"ordinary untagged transition");
            assertAll(()->assertEquals(1,inside,1e-5,"inside emitter"),
                    ()->assertEquals(.1f,outside,1e-5,"outside emitter, no fitted line"),
                    ()->assertEquals(.1f,corner,1e-5,"outside emitter, intersecting lines"),
                    ()->assertEquals(ordinary,emitterInOuterRing,1e-5,"a coplanar emitter is not outer-ring receiver support"));
        });
    }

    @Test void fullSkyRejectsImpossiblePacketEndpointsButKeepsCoverageAndRealShadows(){
        withReceiver(false,9,()->{
            texture("ReceiverPlaneSampler",3,0,0,.02f,.02f);
            int primary=texture("InSampler",3,1,1,1,1);texture("IndirectSampler",3,0,0,0,1);
            int motion=texture("ReceiverMotionSampler",9,0,-1281,0,0);
            int packet=texture("PenumbraSampler",3,0,0,0,0);
            int all=0x1249249; // All nine sites covered, at the low endpoint.
            float lit=probe(packet,16,16,all);
            assertEquals(16/15.5,lit,1e-5);
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"legitimate sun shadow");
            assertEquals(10/15.5,probe(packet,0,0,all),1e-5,"recover the shadow, not white");
            assertEquals(10/15.5,probe(packet,16,16,all),1e-5,"a replicated lit centre in a consistent shadow");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            glTextureSubImage2D(primary,0,1,1,1,1,GL_RGBA,GL_FLOAT,new float[]{.636f,.636f,.636f,1});
            assertEquals(10/15.5,probe(packet,10,10,all),1e-5,"do not override a measured shadow edge");
            glClearTexImage(primary,0,GL_RGBA,GL_FLOAT,new float[]{1,1,1,1});
            assertEquals(lit,probe(packet,12,12,all),1e-5,"flat centre replication contradicts primary");
            assertEquals(lit,probe(packet,10,16,7|(7<<6)|(1<<12)|(7<<18)|(7<<24)),1e-5,"isolated centre on a supported flat plane");
            assertEquals(12/15.5,probe(packet,12,12,1<<12),1e-5,"sparse coverage is not a replicated centre");
            assertEquals(lit,probe(packet,0,0,all),1e-5,"zero packet on a sunlit blade");
            assertEquals(lit,probe(packet,2,2,all),1e-5,"nonzero outlier");
            assertEquals(lit,probe(packet,0,16,all|(6<<12)),1e-5,"mixed packet");
            assertEquals(lit,probe(packet,16,0,all|(6<<12)),1e-5,"reversed endpoints");
            assertEquals((10+6./9)/15.5,probe(packet,10,16,all|(6<<12)),1e-5,"valid subpixel edge");
            assertEquals(10/15.5,probe(packet,10,16,all&~(7<<12)),1e-5,"coverage hole");
            glClearTexImage(motion,0,GL_RGBA,GL_FLOAT,new float[]{0,-1535,0,0});
            assertEquals(2/15.5,probe(packet,2,2,all),1e-5,"a sheltered receiver may be dark");
        });
    }
}
