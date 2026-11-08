package top.ceroxe.mcvulkanrt.benchmark;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Hidden fixture: real resize events and installed mouse callbacks, with explicit synthetic points. */
public final class ManualGeometryChecks {
    public static void run(ClientGameTestContext context){
        context.runOnClient(client->{
            ManualInputControl.activate(client);
            var window=client.getWindow();
            var previousScreen=client.gui.screen();
            int previousScale=client.options.guiScale().get();
            var probe=new HitScreen();
            client.gui.setScreen(probe);
            // Retrieve and reinstall the actual callbacks registered by MouseHandler.setup.
            var move=GLFW.glfwSetCursorPosCallback(window.handle(),null);
            var click=GLFW.glfwSetMouseButtonCallback(window.handle(),null);
            if(move==null||click==null)throw new AssertionError("Native mouse callbacks missing");
            GLFW.glfwSetCursorPosCallback(window.handle(),move);
            GLFW.glfwSetMouseButtonCallback(window.handle(),click);
            StringBuilder csv=new StringBuilder("requested_width,requested_height,native_width,native_height,framebuffer_width,framebuffer_height,gui_width,gui_height,gui_scale,checked_points\n");
            int points=0;
            try {
            for(int scale:new int[]{0,2,4})for(int[] size:new int[][]{{960,540},{1600,1000},{2560,1490},{2048,1152},{1280,720},{1600,1000}}){
                client.options.guiScale().set(scale);
                GLFW.glfwSetWindowSize(window.handle(),size[0],size[1]);
                for(int i=0;i<3;i++)GLFW.glfwPollEvents();
                try(var stack=MemoryStack.stackPush()){
                    var a=stack.mallocInt(1);var b=stack.mallocInt(1);
                    GLFW.glfwGetWindowSize(window.handle(),a,b);int width=a.get(0),height=b.get(0);
                    if(window.getScreenWidth()!=width||window.getScreenHeight()!=height)
                        throw new AssertionError("Stale manual logical size: native="+width+"x"+height+" MC="+window.getScreenWidth()+"x"+window.getScreenHeight());
                    GLFW.glfwGetFramebufferSize(window.handle(),a,b);int fw=a.get(0),fh=b.get(0);
                    if(window.getWidth()!=fw||window.getHeight()!=fh)
                        throw new AssertionError("Stale manual framebuffer: native="+fw+"x"+fh+" MC="+window.getWidth()+"x"+window.getHeight());
                    // The real game consumes the resize notification between frames. This fixture
                    // runs in one render task, so explicitly perform that GUI layout step here.
                    client.resizeGui();
                    if(probe.width!=window.getGuiScaledWidth()||probe.height!=window.getGuiScaledHeight())
                        throw new AssertionError("Screen layout not resized with framebuffer");
                    if(GLFW.glfwGetWindowAttrib(window.handle(),GLFW.GLFW_VISIBLE)!=GLFW.GLFW_FALSE)
                        throw new AssertionError("Hidden geometry fixture exposed a window");
                    for(double fx:new double[]{.05,.5,.95})for(double fy:new double[]{.05,.5,.95}){
                        double expectedX=fx*window.getGuiScaledWidth(),expectedY=fy*window.getGuiScaledHeight();
                        double actualX=MouseHandler.getScaledXPos(window,fx*width),actualY=MouseHandler.getScaledYPos(window,fy*height);
                        if(Math.abs(actualX-expectedX)>1e-6||Math.abs(actualY-expectedY)>1e-6)
                            throw new AssertionError("Manual hover mapping differs from displayed GUI position");
                        probe.target.setX((int)Math.round(expectedX)-5);
                        probe.target.setY((int)Math.round(expectedY)-5);
                        // Prime ignoreFirstMove, then exercise accumulated motion and screen dispatch.
                        move.invoke(window.handle(),fx*width-1,fy*height-1);
                        move.invoke(window.handle(),fx*width,fy*height);
                        probe.hoverX=probe.hoverY=Double.NaN;
                        client.mouseHandler.handleAccumulatedMovement();
                        if(Math.abs(probe.hoverX-expectedX)>1e-6||Math.abs(probe.hoverY-expectedY)>1e-6
                                ||!Double.isFinite(probe.hoverX)||!probe.target.isMouseOver(probe.hoverX,probe.hoverY))
                            throw new AssertionError("Installed mouse callback did not hover displayed target");
                        int clicks=probe.clicks;
                        click.invoke(window.handle(),GLFW.GLFW_MOUSE_BUTTON_LEFT,GLFW.GLFW_PRESS,0);
                        click.invoke(window.handle(),GLFW.GLFW_MOUSE_BUTTON_LEFT,GLFW.GLFW_RELEASE,0);
                        if(probe.clicks!=clicks+1)throw new AssertionError("Displayed target not clicked through MouseHandler");
                        points++;
                    }
                    csv.append(size[0]).append(',').append(size[1]).append(',').append(width).append(',').append(height).append(',').append(fw).append(',').append(fh).append(',').append(window.getGuiScaledWidth()).append(',').append(window.getGuiScaledHeight()).append(',').append(scale).append(",9\n");
                }
            }
            } finally {client.options.guiScale().set(previousScale);client.gui.setScreen(previousScreen);}
            try{Path out=Path.of(System.getProperty("mcvulkanrt.geometryOutput"));Files.createDirectories(out.getParent());Files.writeString(out,csv,StandardCharsets.UTF_8);}
            catch(java.io.IOException e){throw new IllegalStateException(e);}
            MCVulkanRTClient.LOG.info("MANUAL_WINDOW_GEOMETRY_OK: sizes=6 scales=3 checkedPoints={} syntheticCallbackPoints=true emulatedFocus=true nativeResizeCallbacks=true hoverAndClick=true",points);
        });
    }
    private static final class HitScreen extends Screen {
        Button target;
        int clicks;
        double hoverX,hoverY;
        HitScreen(){super(Component.literal("Window geometry callback fixture"));}
        @Override protected void init(){target=addRenderableWidget(Button.builder(Component.literal("hit"),b->clicks++).bounds(0,0,10,10).build());}
        @Override public void mouseMoved(double x,double y){hoverX=x;hoverY=y;super.mouseMoved(x,y);}
    }
}
