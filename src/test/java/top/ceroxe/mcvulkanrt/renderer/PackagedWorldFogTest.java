package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import top.ceroxe.mcvulkanrt.shaders.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Tag("native")
class PackagedWorldFogTest {
    @Test void actualMinecraftSourcesSelectAndLinkBothPackagedStages() throws Exception {
        assertTrue(glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,4); glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,5);
        long window=glfwCreateWindow(8,8,"offline fog test",0,0);
        assertNotEquals(0L,window);
        try(var mc=new ZipFile(Path.of(ShaderManager.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toFile())) {
            glfwMakeContextCurrent(window); GL.createCapabilities();
            if(!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
            Map<Identifier,Resource> files=new HashMap<>();
            mc.stream().filter(e->e.getName().startsWith("assets/minecraft/shaders/")&&!e.isDirectory()).forEach(e->
                    files.put(Identifier.withDefaultNamespace(e.getName().substring("assets/minecraft/".length())),new Resource(null,()->mc.getInputStream(e))));
            var preprocessor=ShaderManager.class.getDeclaredMethod("createPreprocessor",Map.class,Identifier.class);
            preprocessor.setAccessible(true);
            Map<Identifier,String> stages=new HashMap<>();
            ShaderSource source=(id,type)->stages.computeIfAbsent(type.idConverter().idToFile(id),file->{
                try(var in=files.get(file).openAsReader()) {
                    var glsl=(GlslPreprocessor)preprocessor.invoke(null,files,file);
                    return String.join("",glsl.process(org.apache.commons.io.IOUtils.toString(in)));
                } catch(Exception e) { throw new AssertionError(file.toString(),e); }
            });
            Set<Identifier> linked=new HashSet<>();
            for(var p:RenderPipelines.getStaticPipelines()) {
                var id=WorldFogPrograms.select(p,source);
                if(id==null) continue;
                linked.add(id);
                var defines=p.getShaderDefines();
                try(var v=PrecompiledDisplayShaders.loadOpenGl(id,ShaderType.VERTEX,defines);
                    var f=PrecompiledDisplayShaders.loadOpenGl(id,ShaderType.FRAGMENT,defines);
                    var program=GlProgram.link(v,f,p.getVertexFormatBindings(),p.getLocation().toString());
                    var vkV=PrecompiledDisplayShaders.vulkanModule(id,ShaderType.VERTEX,defines);
                    var vkF=PrecompiledDisplayShaders.vulkanModule(id,ShaderType.FRAGMENT,defines)) {
                    PrecompiledDisplayShaders.setupOpenGlBindings(program,p.getBindGroupLayouts());
                    assertEquals(0x07230203,vkV.spirv().getInt(0));
                    assertEquals(0x07230203,vkF.spirv().getInt(0));
                }
            }
            try(var in=getClass().getResourceAsStream("/"+WorldFogLayout.INDEX)) {
                assertEquals(new String(Objects.requireNonNull(in).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).lines().count(),linked.size());
            }
            assertNotNull(WorldFogPrograms.select(RenderPipelines.SOLID_TERRAIN,source));
            assertNull(WorldFogPrograms.select(RenderPipelines.SOLID_TERRAIN,(id,t)->source.get(id,t)+"\n// resource pack"));
        } finally { GL.setCapabilities(null);glfwMakeContextCurrent(0);glfwDestroyWindow(window);glfwTerminate(); }
    }
}
