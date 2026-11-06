package top.ceroxe.mcvulkanrt.renderer;

import java.nio.file.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.RtxptPresenter;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.MinecraftRtxptSession;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL45.*;

@Tag("native") @Tag("rtxpt")
final class RtxptInteropNativeTest {
    @Test void sharedFramesMatchNativePixelsAndRetireAcrossResizeAndReopen() throws Exception {
        assertTrue(GLFW.glfwInit());
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        long window = GLFW.glfwCreateWindow(320, 180, "MC RTXPT GPU interop smoke", 0, 0);
        assertNotEquals(0, window);
        GLFW.glfwMakeContextCurrent(window); GL.createCapabilities();
        try {
            for (int round=0; round<2; round++) {
                try (var session = new MinecraftRtxptSession(TerrainRenderer.configuration()); var presenter = new RtxptPresenter()) {
                    var renderer = session.renderer();
                    boolean transparent = round == 1;
                    if (transparent) renderer.extension(SceneLightingControl.class).orElseThrow().transparentBackground();
                    renderer.apply(SceneTransaction.builder(1).resetScene()
                            .upsert(MaterialAsset.builder(1).doubleSided(true).baseColorRgba8(0xff4040ff).roughness(1).build())
                            .upsert(MeshAsset.triangles(1, new float[]{-1,-1,0,1,-1,0,1,1,0,-1,1,0}, new int[]{0,1,2,2,3,0},1))
                            .upsert(SceneInstance.builder(1,1).build()).build());
                    long sequence=0;
                    for (int width : new int[]{320,480,320}) {
                        int height=width*9/16;
                        presenter.retire(); session.retireSharedFrames();
                        int texture=glCreateTextures(GL_TEXTURE_2D);
                        glTextureStorage2D(texture,1,GL_RGBA8,width,height);
                        try {
                            for(int i=0;i<8;i++) {
                                if (transparent) {
                                    try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                                        glClearTexImage(texture,0,GL_RGBA,GL_UNSIGNED_BYTE,stack.bytes((byte)64,(byte)120,(byte)200,(byte)255));
                                    }
                                    presenter.captureBackground(texture,width,height);
                                }
                                renderer.submit(RenderFrameRequest.builder(++sequence,width,height,
                                        CameraState.lookAt(0,0,4,0,0,0).aspectRatio((double)width/height).build())
                                        .minimumSceneRevision(1).environment(EnvironmentState.builder().skyRadiance(1,1,1).ambientIntensity(1).build()).build());
                                var shared=session.sharedFrame(sequence);
                                assertEquals(transparent ? top.ceroxe.rt.renderer.api.interop.vulkan.D3D12SharedFrame.AlphaMode.PREMULTIPLIED
                                        : top.ceroxe.rt.renderer.api.interop.vulkan.D3D12SharedFrame.AlphaMode.OPAQUE,shared.alphaMode());
                                assertTrue(presenter.present(shared,texture,width,height));
                            }
                            glFinish(); session.host().awaitIdle();
                            Path source=Path.of("build/rtxpt-smoke/native-"+round+"-"+width+".png").toAbsolutePath();
                            Files.createDirectories(source.getParent());session.host().capture(source);
                            var png=ImageIO.read(source.toFile());
                            var pixels=MemoryUtil.memAlloc(width*height*4);
                            try {
                                glGetTextureImage(texture,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
                                long error=0;int max=0,nonBlack=0,misses=0,edges=0;
                                for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
                                    int rgb=png.getRGB(x,y),p=((height-1-y)*width+x)*4;
                                    int alpha=(rgb>>>24)&255;
                                    if(alpha==0) misses++; else if(alpha<255) edges++;
                                    for(int c=0;c<3;c++) {
                                        int actual=Byte.toUnsignedInt(pixels.get(p+c)), expected=(rgb >>> (16-8*c))&255;
                                        if(transparent) expected=encode(decode(expected)+decode(new int[]{64,120,200}[c])*(1-alpha/255.0));
                                        int delta=Math.abs(actual-expected);error+=delta;max=Math.max(max,delta);if(actual>20)nonBlack++;
                                    }
                                }
                                assertTrue(nonBlack>width*height/2,"GPU output must contain the rendered scene");
                                assertTrue(max<=1,"Shared GPU color/orientation differs from RTXPT capture: max="+max+", sum="+error);
                                if(transparent) { assertTrue(misses>width*height/4); assertTrue(edges>0,"RR must supply partial coverage edges"); }
                                System.out.println("RTXPT_GPU_INTEROP_OK round="+round+" extent="+width+"x"+height+" transparent="+transparent+" misses="+misses+" edges="+edges+" maxPixelError="+max+" status="+session.host().runtimeStatus());
                            } finally {MemoryUtil.memFree(pixels);}
                        } finally {glDeleteTextures(texture);}
                    }
                    presenter.retire();session.retireSharedFrames();
                }
            }
        } finally {
            GL.setCapabilities(null);GLFW.glfwMakeContextCurrent(0);GLFW.glfwDestroyWindow(window);GLFW.glfwTerminate();
        }
    }
    private static double decode(int value) {double s=value/255.0;return s<=.04045?s/12.92:Math.pow((s+.055)/1.055,2.4);}
    private static int encode(double value) {return (int)Math.round(Math.clamp(value<=.0031308?value*12.92:1.055*Math.pow(value,1/2.4)-.055,0,1)*255);}
}
