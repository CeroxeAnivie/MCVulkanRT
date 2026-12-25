package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.lwjgl.opengl.GL33.*;

/** Resolve the same vanilla sources and packaged Fog override that Minecraft imports. */
final class WorldShaderFixture {
    private static final Pattern IMPORT = Pattern.compile("(?m)^#moj_import <minecraft:([a-z_]+\\.glsl)>$");

    static String resource(String path) {
        try {
            var urls = WorldShaderFixture.class.getClassLoader().getResources("assets/minecraft/shaders/" + path);
            while (urls.hasMoreElements()) {
                try (var input = urls.nextElement().openStream()) {
                    String source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    if (!path.equals("include/fog.glsl") || source.contains("vec4 FogAirMedium;")) return source;
                }
            }
            throw new AssertionError("Missing shader resource " + path);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    static String expand(String source) {
        // The raw terrain fixtures bypass OfflineShaders, including its recursive mod imports.
        if(source.contains("#moj_import <mcvulkanrt:surface_correspondence.glsl>")
                ||source.contains("#moj_import <mcvulkanrt:receiver_fill.glsl>"))source=expandMod(source,0);
        // OfflineShaders compiles for GLSL 450. Keep the raw 330 fixtures (and their
        // injected defines), but require the same native half packing for contour payloads.
        if (source.contains("packHalf2x16(")) {
            source = source.replaceFirst("(?m)^#version 330$", "$0\n#extension GL_ARB_shading_language_packing : require");
        }
        return IMPORT.matcher(source).replaceAll(m -> Matcher.quoteReplacement(resource("include/" + m.group(1))
                .replaceFirst("(?m)^#version [^\\r\\n]+", "")));
    }

    private static final Pattern MOD_IMPORT=Pattern.compile("(?m)^#moj_import <mcvulkanrt:([a-z0-9_]+\\.glsl)>$");
    private static String expandMod(String source,int depth){
        if(depth>16)throw new AssertionError("Recursive shader import");
        return MOD_IMPORT.matcher(source).replaceAll(m->{
            var path="assets/mcvulkanrt/shaders/core/"+m.group(1);
            try(var in=WorldShaderFixture.class.getClassLoader().getResourceAsStream(path)){
                if(in==null)throw new AssertionError("Missing shader resource "+path);
                return Matcher.quoteReplacement(expandMod(new String(in.readAllBytes(),StandardCharsets.UTF_8),depth+1));
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        });
    }

    static void bindNeutralFog(int program) {
        int fog = glGetUniformBlockIndex(program, "Fog");
        if (fog == GL_INVALID_INDEX) return;
        // One zero block per hidden context, shared by its neutral-fog comparison programs.
        int binding = 12;
        if (glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, binding) == 0) {
            int buffer = glGenBuffers();
            glBindBuffer(GL_UNIFORM_BUFFER, buffer);
            // OpticalFrame includes the evidence flags after its scalar row.
            glBufferData(GL_UNIFORM_BUFFER, new float[3 * 16 + 8], GL_STATIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER, binding, buffer);
        }
        glUniformBlockBinding(program, fog, binding);
        int optical = glGetUniformBlockIndex(program, "OpticalFrame");
        if (optical != GL_INVALID_INDEX) glUniformBlockBinding(program, optical, binding);
    }
}
