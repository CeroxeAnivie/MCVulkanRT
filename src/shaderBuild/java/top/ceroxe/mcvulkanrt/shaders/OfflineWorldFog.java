package top.ceroxe.mcvulkanrt.shaders;

import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import net.minecraft.client.renderer.RenderPipelines;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Compile just the built-in draws which consume world-distance fog, not the entire vanilla client. */
record OfflineWorldFog(OfflineShaders compiler, ZipFile minecraft, Path output, String medium) {
    private static final Pattern IO = Pattern.compile("(?m)^(?:flat )?(in|out) \\w+ (\\w+);");

    void build() throws IOException {
        var entries = new TreeMap<String,String>();
        for (var p : RenderPipelines.getStaticPipelines()) {
            String key = WorldFogLayout.key(p);
            if (entries.containsKey(key)) continue;
            String vs = p.getVertexShader().getPath() + ".vsh", fs = p.getFragmentShader().getPath() + ".fsh";
            String fragment = read(fs);
            if (!fragment.contains("<minecraft:fog.glsl>") || !fragment.contains("FogRenderDistanceStart")
                    || (!fragment.contains("apply_fog(") && !fragment.contains("total_fog_value("))) continue;
            var d = p.getShaderDefines();
            if ((fs.equals("core/text.fsh") && d.flags().contains("IS_GUI"))
                    || (fs.startsWith("core/text") && d.flags().contains("IS_SEE_THROUGH"))) continue;
            String id = "air/" + WorldFogLayout.hash(key).substring(0,24);
            String v = expanded(vs, true), f = expanded(fs, true);
            var attrs = new ArrayList<>(WorldFogLayout.attributes(p));
            var links = new ArrayList<String>();
            collect(v, "in", attrs); // Inactive inputs can be absent from this particular vertex format.
            collect(v, "out", links);
            collect(f, "in", links);
            for (String stage : List.of("vsh", "fsh")) {
                String source = (stage.equals("vsh") ? v : f).replaceFirst("(?m)^#version [^\\r\\n]+", "#version 450");
                compiler.compile("gl", id, stage, OfflineShaders.bindOpenGl(stage,source,attrs,links),d.values(),d.flags());
                compiler.compile("vk", id, stage, source,d.values(),d.flags());
            }
            entries.put(key, String.join("\t", id, WorldFogLayout.hash(expanded(vs,false)), WorldFogLayout.hash(expanded(fs,false))));
        }
        if (entries.isEmpty()) throw new IOException("No world fog pipelines found in the Minecraft build input");
        Path index = output.resolve(WorldFogLayout.INDEX);
        Files.createDirectories(index.getParent());
        Files.write(index, entries.entrySet().stream().map(e -> e.getKey()+"\t"+e.getValue()).toList(), UTF_8);
    }

    private static void collect(String source,String qualifier,List<String> names) {
        var fields = IO.matcher(source);
        while (fields.find()) if (fields.group(1).equals(qualifier) && !names.contains(fields.group(2))) names.add(fields.group(2));
    }

    private String expanded(String path, boolean withMedium) throws IOException {
        var imported = new HashSet<String>();
        var preprocessor = new GlslPreprocessor() {
            @Override public String applyImport(boolean relative, String name) {
                if (relative || !name.startsWith("minecraft:")) throw new IllegalArgumentException("Unexpected world shader import: " + name);
                if (!imported.add(name)) return null;
                if (withMedium && name.equals("minecraft:fog.glsl")) return medium;
                try { return read("include/" + name.substring(10)); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
        };
        return String.join("", preprocessor.process(read(path)));
    }

    private String read(String path) throws IOException {
        var entry = minecraft.getEntry("assets/minecraft/shaders/" + path);
        if (entry == null) throw new IOException("Missing vanilla shader: " + path);
        try (var stream = minecraft.getInputStream(entry)) { return new String(stream.readAllBytes(), UTF_8); }
    }
}
