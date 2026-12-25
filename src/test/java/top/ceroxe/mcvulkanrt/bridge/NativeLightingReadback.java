package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import top.ceroxe.rt.renderer.api.LightingFrameLease;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import static org.lwjgl.opengl.GL45C.*;

/** Test-only readback through the production D3D12 import and shared-fence path. */
public final class NativeLightingReadback implements AutoCloseable {
    private final long window;
    private final GLCapabilities capabilities;
    private final LightingFrameCopy copy;
    public NativeLightingReadback() {
        if(!GLFW.glfwInit())throw new IllegalStateException("GLFW initialization failed");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        window=GLFW.glfwCreateWindow(64,64,"Hidden native lighting readback",0,0);
        if(window==0)throw new IllegalStateException("Hidden GL context unavailable");
        GLFW.glfwMakeContextCurrent(window);capabilities=GL.createCapabilities();copy=new LightingFrameCopy();
    }
    private void current(){GLFW.glfwMakeContextCurrent(window);GL.setCapabilities(capabilities);}
    public ByteBuffer read(LightingFrameLease lease) {
        current();var frame=lease.frame();int texture=glCreateTextures(GL_TEXTURE_2D);
        boolean hdr=frame.encoding()==NativeLightingPlan.Encoding.HDR_FLOAT16;
        try {
            glTextureStorage2D(texture,1,hdr?GL_RGBA16F:GL_RGBA8,frame.width(),frame.height());
            copy.copy(lease,texture);
            var pixels=ByteBuffer.allocateDirect(Math.multiplyExact(Math.multiplyExact(frame.width(),frame.height()),hdr?16:4));
            glGetTextureImage(texture,0,GL_RGBA,hdr?GL_FLOAT:GL_UNSIGNED_BYTE,pixels);
            int error=glGetError();if(error!=GL_NO_ERROR)throw new IllegalStateException("Native readback GL error: "+error);
            return pixels.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        } finally {glDeleteTextures(texture);}
    }
    @Override public void close(){current();copy.close();GLFW.glfwMakeContextCurrent(0);GL.setCapabilities(null);GLFW.glfwDestroyWindow(window);}
}
