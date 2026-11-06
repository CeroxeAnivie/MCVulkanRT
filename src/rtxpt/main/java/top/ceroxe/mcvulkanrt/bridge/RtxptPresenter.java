package top.ceroxe.mcvulkanrt.bridge;

import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;
import com.mojang.blaze3d.opengl.GlTexture;
import net.minecraft.client.Minecraft;
import top.ceroxe.rt.renderer.api.interop.vulkan.D3D12SharedFrame;
import top.ceroxe.mcvulkanrt.diagnostics.GlCosts;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL45.*;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.*;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.*;

/** One D3D12 -> OpenGL transfer, with linear coverage composition over MC's native sky. */
public final class RtxptPresenter implements AutoCloseable {
    private record Imported(D3D12SharedFrame descriptor, int memory, int texture, int semaphore, int framebuffer) { }
    private final Map<Long, Imported> images = new HashMap<>();
    private int destinationFramebuffer;
    private int background, backgroundWidth, backgroundHeight, program, vertexArray;
    private boolean backgroundReady;
    private long backgroundCaptures, composedFrames;
    public record CompositionProbe(long skyPixels,long partialPixels,long surfacePixels,int maximumError,java.nio.file.Path directory) {}
    private java.nio.file.Path probeRequest;
    private CompositionProbe probeResult;
    /** Explicit one-frame diagnostic readback; never enabled in normal presentation. */
    public void requestProbe(java.nio.file.Path directory) { probeRequest=directory;probeResult=null; }
    public CompositionProbe probeResult() { return probeResult; }
    private long adapterLuid;
    private boolean initialized;
    public long backgroundCaptures() { return backgroundCaptures; }
    public long composedFrames() { return composedFrames; }

    public void captureBackground() {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (!(target.getColorTexture() instanceof GlTexture texture))
            throw new IllegalStateException("Native sky capture requires OpenGL");
        captureBackground(texture.glId(), target.width, target.height);
    }
    /** GPU copy before the opaque terrain pass. No native depth or CPU pixels are involved. */
    public void captureBackground(int texture, int width, int height) {
        try (var cost = RenderCosts.begin(RenderCosts.Stage.BACKGROUND_CAPTURE); var gpu = GlCosts.begin(6)) {
            if (background == 0 || backgroundWidth != width || backgroundHeight != height) {
                if (background != 0) glDeleteTextures(background);
                background = glCreateTextures(GL_TEXTURE_2D);
                glTextureStorage2D(background, 1, GL_RGBA8, width, height);
                glTextureParameteri(background, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                glTextureParameteri(background, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                backgroundWidth = width; backgroundHeight = height;
            }
            GL43.glCopyImageSubData(texture, GL_TEXTURE_2D, 0, 0, 0, 0,
                    background, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
            check("capture native sky");
            backgroundReady = true; backgroundCaptures++;
        }
    }

    public void initialize() {
        if (initialized) return;
        var caps = GL.getCapabilities();
        if (!(caps.OpenGL45 || caps.GL_ARB_direct_state_access)
                || !caps.GL_EXT_memory_object_win32 || !caps.GL_EXT_semaphore_win32)
            throw new IllegalStateException("RTXPT delivery requires GL D3D12 external memory and fences");
        try (var stack = MemoryStack.stackPush()) {
            var bytes = stack.malloc(8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            EXTMemoryObject.glGetUnsignedBytevEXT(EXTMemoryObjectWin32.GL_DEVICE_LUID_EXT, bytes);
            adapterLuid = bytes.getLong(0);
        }
        destinationFramebuffer = glCreateFramebuffers();
        try {
            check("initialize GL/D3D12 bridge");
            initialized = true;
        } catch (RuntimeException | Error failure) {
            if (destinationFramebuffer != 0) glDeleteFramebuffers(destinationFramebuffer);
            destinationFramebuffer = 0;
            throw failure;
        }
    }

    public boolean present(D3D12SharedFrame frame) {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (!(target.getColorTexture() instanceof GlTexture texture))
            throw new IllegalStateException("RTXPT Minecraft presentation requires the OpenGL host");
        return present(frame, texture.glId(), target.width, target.height);
    }
    /** Same transfer used by the native smoke; destination remains owned by the host. */
    public boolean present(D3D12SharedFrame frame, int destination, int width, int height) {
        initialize();
        if (frame.adapterLuid() != adapterLuid)
            throw new IllegalStateException("RTXPT and Minecraft must use the same GPU adapter");
        var image = images.get(frame.resourceId());
        if (image == null) {
            image = importFrame(frame);
            images.put(frame.resourceId(), image);
        } else if (image.descriptor.memoryHandle() != frame.memoryHandle()
                || image.descriptor.fenceHandle() != frame.fenceHandle()
                || image.descriptor.width() != frame.width() || image.descriptor.height() != frame.height()) {
            throw new IllegalStateException("RTXPT resource generation changed its allocation");
        }
        boolean consumed = false;
        try (var scope = RenderCosts.begin(RenderCosts.Stage.EXTERNAL_COPY);
             var gpu = GlCosts.begin(2); var stack = MemoryStack.stackPush()) {
            var textures = stack.ints(image.texture);
            var layouts = stack.ints(GL_LAYOUT_GENERAL_EXT);
            // CPU time to enqueue a GPU wait, not CPU time waiting for the producer fence.
            try(var wait=RenderCosts.begin(RenderCosts.Stage.GL_READY_ENQUEUE)) {
                glSemaphoreParameterui64EXT(image.semaphore, GL_D3D12_FENCE_VALUE_EXT, frame.readyValue());
                nglWaitSemaphoreEXT(image.semaphore, 0, 0, 1, org.lwjgl.system.MemoryUtil.memAddress(textures), org.lwjgl.system.MemoryUtil.memAddress(layouts));
                check("wait RTXPT ready");
            }
            consumed = true;
            if (destination == 0 || width != frame.width() || height != frame.height()) return false;
            glNamedFramebufferTexture(destinationFramebuffer, GL_COLOR_ATTACHMENT0, destination, 0);
            boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
            boolean srgb = glIsEnabled(GL_FRAMEBUFFER_SRGB);
            if (scissor) glDisable(GL_SCISSOR_TEST);
            if (srgb) glDisable(GL_FRAMEBUFFER_SRGB);
            try {
                if (frame.alphaMode() == D3D12SharedFrame.AlphaMode.PREMULTIPLIED) {
                    if (!backgroundReady || backgroundWidth != width || backgroundHeight != height)
                        throw new IllegalStateException("Transparent RT frame has no matching current native sky");
                    compose(image.texture, width, height);
                    backgroundReady = false; composedFrames++;
                    if(probeRequest!=null) {
                        probeResult=probe(image.texture,destination,width,height,probeRequest);
                        probeRequest=null;
                    }
                } else {
                    // D3D's row zero is the top; Minecraft's GL render target uses bottom row zero.
                    glBlitNamedFramebuffer(image.framebuffer, destinationFramebuffer,
                            0, frame.height(), frame.width(), 0, 0, 0, frame.width(), frame.height(), GL_COLOR_BUFFER_BIT, GL_NEAREST);
                    check("blit RTXPT color");
                }
            } finally {
                if (scissor) glEnable(GL_SCISSOR_TEST);
                if (srgb) glEnable(GL_FRAMEBUFFER_SRGB);
            }
            return true;
        } finally {
            // Even skipped outputs must return the slot. GPU ordering, never glFinish per frame.
            if (consumed) try (var stack = MemoryStack.stackPush()) {
                try(var signal=RenderCosts.begin(RenderCosts.Stage.GL_COMPLETION_SIGNAL)) {
                    glSemaphoreParameterui64EXT(image.semaphore, GL_D3D12_FENCE_VALUE_EXT, frame.completionValue());
                    nglSignalSemaphoreEXT(image.semaphore, 0, 0, 1, org.lwjgl.system.MemoryUtil.memAddress(stack.ints(image.texture)),
                            org.lwjgl.system.MemoryUtil.memAddress(stack.ints(GL_LAYOUT_GENERAL_EXT)));
                    check("signal RTXPT completion");
                }
                try(var flush=RenderCosts.begin(RenderCosts.Stage.GL_FLUSH)) {
                    glFlush();check("flush RTXPT completion");
                }
            }
        }
    }

    private void compose(int foreground, int width, int height) {
        if (program == 0) {
            int vertex = shader(GL20.GL_VERTEX_SHADER, """
                    #version 450 core
                    out vec2 uv;
                    void main() {
                        uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                        gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
                    }
                    """);
            int fragment = shader(GL20.GL_FRAGMENT_SHADER, """
                    #version 450 core
                    layout(binding=0) uniform sampler2D foreground;
                    layout(binding=1) uniform sampler2D background;
                    in vec2 uv;
                    layout(location=0) out vec4 color;
                    vec3 decode(vec3 s) {
                        return mix(s / 12.92, pow((s + 0.055) / 1.055, vec3(2.4)), greaterThan(s, vec3(0.04045)));
                    }
                    vec3 encode(vec3 l) {
                        l = max(l, vec3(0));
                        return mix(l * 12.92, 1.055 * pow(l, vec3(1.0/2.4)) - 0.055, greaterThan(l, vec3(0.0031308)));
                    }
                    void main() {
                        vec4 f = texture(foreground, vec2(uv.x, 1.0 - uv.y));
                        vec3 b = texture(background, uv).rgb;
                        color = vec4(encode(decode(f.rgb) + decode(b) * (1.0 - f.a)), 1.0);
                    }
                    """);
            program = GL20.glCreateProgram();
            try {
                GL20.glAttachShader(program, vertex); GL20.glAttachShader(program, fragment); GL20.glLinkProgram(program);
                if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL_FALSE)
                    throw new IllegalStateException("Sky compositor: " + GL20.glGetProgramInfoLog(program));
                vertexArray = glCreateVertexArrays();
            } catch (RuntimeException failure) { GL20.glDeleteProgram(program); program = 0; throw failure; }
            finally { GL20.glDeleteShader(vertex); GL20.glDeleteShader(fragment); }
        }
        try (var cost = RenderCosts.begin(RenderCosts.Stage.COMPOSITE_DRAW); var gpu = GlCosts.begin(4);
             var stack = MemoryStack.stackPush()) {
            int oldProgram = glGetInteger(GL20.GL_CURRENT_PROGRAM), oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int oldFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), active = glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            var viewport = stack.mallocInt(4); glGetIntegerv(GL_VIEWPORT, viewport);
            var mask = stack.malloc(4); glGetBooleanv(GL_COLOR_WRITEMASK, mask);
            int[] enables = {GL_BLEND, GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST};
            boolean[] wasEnabled = new boolean[enables.length];
            int sampler0 = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, 0), sampler1 = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, 1);
            GL13.glActiveTexture(GL13.GL_TEXTURE0); int texture0 = glGetInteger(GL_TEXTURE_BINDING_2D);
            GL13.glActiveTexture(GL13.GL_TEXTURE1); int texture1 = glGetInteger(GL_TEXTURE_BINDING_2D);
            try {
                for (int i=0;i<enables.length;i++) { wasEnabled[i]=glIsEnabled(enables[i]); glDisable(enables[i]); }
                glColorMask(true,true,true,true);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destinationFramebuffer); glViewport(0,0,width,height);
                GL20.glUseProgram(program); glBindVertexArray(vertexArray);
                glBindTextureUnit(0,foreground); glBindTextureUnit(1,background);
                GL33.glBindSampler(0,0); GL33.glBindSampler(1,0);
                glDrawArrays(GL_TRIANGLES,0,3); check("compose native sky and RTXPT coverage");
            } finally {
                glBindTextureUnit(0,texture0); glBindTextureUnit(1,texture1);
                GL33.glBindSampler(0,sampler0); GL33.glBindSampler(1,sampler1); GL13.glActiveTexture(active);
                GL20.glUseProgram(oldProgram); glBindVertexArray(oldVao); glBindFramebuffer(GL_DRAW_FRAMEBUFFER,oldFbo);
                glViewport(viewport.get(0),viewport.get(1),viewport.get(2),viewport.get(3));
                glColorMask(mask.get(0)!=0,mask.get(1)!=0,mask.get(2)!=0,mask.get(3)!=0);
                for(int i=0;i<enables.length;i++) if(wasEnabled[i]) glEnable(enables[i]);
            }
        }
    }
    private static int shader(int type, String source) {
        int shader = GL20.glCreateShader(type); GL20.glShaderSource(shader,source); GL20.glCompileShader(shader);
        if(GL20.glGetShaderi(shader,GL20.GL_COMPILE_STATUS)==GL_FALSE) {
            String error=GL20.glGetShaderInfoLog(shader); GL20.glDeleteShader(shader);
            throw new IllegalStateException("Sky compositor shader: "+error);
        }
        return shader;
    }
    private CompositionProbe probe(int foreground,int destination,int width,int height,java.nio.file.Path directory) {
        try(var scope=RenderCosts.begin(RenderCosts.Stage.DIAGNOSTIC_STATE)) {
            int bytes=Math.multiplyExact(width*height,4);
            var f=org.lwjgl.system.MemoryUtil.memAlloc(bytes);var b=org.lwjgl.system.MemoryUtil.memAlloc(bytes);
            var o=org.lwjgl.system.MemoryUtil.memAlloc(bytes);
            try {
                glGetTextureImage(foreground,0,GL_RGBA,GL_UNSIGNED_BYTE,f);
                glGetTextureImage(background,0,GL_RGBA,GL_UNSIGNED_BYTE,b);
                glGetTextureImage(destination,0,GL_RGBA,GL_UNSIGNED_BYTE,o);
                var foreImage=new java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var skyImage=new java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var outputImage=new java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                long sky=0,partial=0,surface=0;int maximum=0;
                for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
                    int fp=((height-1-y)*width+x)*4,p=(y*width+x)*4,alpha=Byte.toUnsignedInt(f.get(fp+3));
                    if(alpha==0)sky++;else if(alpha==255)surface++;else partial++;
                    int fr=alpha<<24,bg=0xff000000,output=0xff000000;
                    for(int c=0;c<3;c++) {
                        int fv=Byte.toUnsignedInt(f.get(fp+c)),bv=Byte.toUnsignedInt(b.get(p+c)),actual=Byte.toUnsignedInt(o.get(p+c));
                        int expected=(int)Math.round(Math.clamp(encode(decode(fv)+decode(bv)*(1-alpha/255.0)),0,1)*255);
                        maximum=Math.max(maximum,Math.abs(expected-actual));
                        fr|=fv<<(16-c*8);bg|=bv<<(16-c*8);output|=actual<<(16-c*8);
                    }
                    foreImage.setRGB(x,height-1-y,fr);skyImage.setRGB(x,height-1-y,bg);outputImage.setRGB(x,height-1-y,output);
                }
                java.nio.file.Files.createDirectories(directory);
                javax.imageio.ImageIO.write(foreImage,"png",directory.resolve("rt-coverage.png").toFile());
                javax.imageio.ImageIO.write(skyImage,"png",directory.resolve("mc-sky.png").toFile());
                javax.imageio.ImageIO.write(outputImage,"png",directory.resolve("composed.png").toFile());
                var result=new CompositionProbe(sky,partial,surface,maximum,directory);
                java.nio.file.Files.writeString(directory.resolve("composition.txt"),result+"\nExplicit GPU readback; exclude this diagnostic frame from performance windows.\n");
                return result;
            } finally {org.lwjgl.system.MemoryUtil.memFree(f);org.lwjgl.system.MemoryUtil.memFree(b);org.lwjgl.system.MemoryUtil.memFree(o);}
        } catch(java.io.IOException failure) {throw new java.io.UncheckedIOException(failure);}
    }
    private static double decode(int value) {double s=value/255.0;return s<=.04045?s/12.92:Math.pow((s+.055)/1.055,2.4);}
    private static double encode(double value) {return value<=.0031308?value*12.92:1.055*Math.pow(value,1/2.4)-.055;}

    private Imported importFrame(D3D12SharedFrame frame) {
        try (var scope = RenderCosts.begin(RenderCosts.Stage.IMAGE_IMPORT)) {
            int memory = glCreateMemoryObjectsEXT(), texture = 0, semaphore = 0, framebuffer = 0;
            try {
                glMemoryObjectParameteriEXT(memory, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
                glImportMemoryWin32HandleEXT(memory, frame.allocationSize(), GL_HANDLE_TYPE_D3D12_RESOURCE_EXT, frame.memoryHandle());
                texture = glCreateTextures(GL_TEXTURE_2D);
                glTextureStorageMem2DEXT(texture, 1, GL_RGBA8, frame.width(), frame.height(), memory, 0);
                glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                semaphore = glGenSemaphoresEXT();
                glImportSemaphoreWin32HandleEXT(semaphore, GL_HANDLE_TYPE_D3D12_FENCE_EXT, frame.fenceHandle());
                framebuffer = glCreateFramebuffers();
                glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, texture, 0);
                if (glCheckNamedFramebufferStatus(framebuffer, GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("Incomplete RTXPT shared framebuffer");
                check("import RTXPT shared image/fence");
                return new Imported(frame, memory, texture, semaphore, framebuffer);
            } catch (RuntimeException | Error failure) {
                if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
                if (semaphore != 0) glDeleteSemaphoresEXT(semaphore);
                if (texture != 0) glDeleteTextures(texture);
                glDeleteMemoryObjectsEXT(memory);
                throw failure;
            }
        }
    }

    /** Call before producer resize/close: GL releases every borrowed resource first. */
    public void retire() {
        if (images.isEmpty()) return;
        try(var wait=RenderCosts.begin(RenderCosts.Stage.GL_RETIRE_WAIT)) { glFinish(); }
        for (var image : images.values()) {
            glDeleteFramebuffers(image.framebuffer);
            glDeleteSemaphoresEXT(image.semaphore);
            glDeleteTextures(image.texture);
            glDeleteMemoryObjectsEXT(image.memory);
        }
        images.clear();
    }
    private static void check(String operation) {
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IllegalStateException(operation + ": GL 0x" + Integer.toHexString(error));
    }
    @Override public void close() {
        try { retire(); }
        finally {
            try { if (destinationFramebuffer != 0) glDeleteFramebuffers(destinationFramebuffer); }
            finally {
                if (background != 0) glDeleteTextures(background);
                if (program != 0) GL20.glDeleteProgram(program);
                if (vertexArray != 0) glDeleteVertexArrays(vertexArray);
                background = program = vertexArray = 0; backgroundReady = false;
                destinationFramebuffer = 0; initialized = false;
            }
        }
    }
}
