package top.ceroxe.mcvulkanrt.shaders;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Choose both stages as one unit. Never mix GL source and SPIR-V in one program,
 * or replace a shader that the player changed in a resource pack. */
public final class WorldFogPrograms {
    private record Variant(Identifier id,String vertexHash,String fragmentHash) {}
    private static final Map<String,Variant> VARIANTS = readIndex();
    private WorldFogPrograms() {}

    public static @Nullable Identifier select(RenderPipeline p, ShaderSource source) {
        if (!p.getFragmentShader().getNamespace().equals("minecraft")) return null;
        var v = VARIANTS.get(WorldFogLayout.key(p));
        if (v == null) return null;
        var vertex = source.get(p.getVertexShader(),ShaderType.VERTEX);
        var fragment = source.get(p.getFragmentShader(),ShaderType.FRAGMENT);
        return vertex != null && fragment != null && v.vertexHash.equals(WorldFogLayout.hash(vertex))
                && v.fragmentHash.equals(WorldFogLayout.hash(fragment)) ? v.id : null;
    }

    private static Map<String,Variant> readIndex() {
        var stream = WorldFogPrograms.class.getResourceAsStream("/" + WorldFogLayout.INDEX);
        if (stream == null) throw new IllegalStateException("Missing offline world fog catalogue");
        var result = new HashMap<String,Variant>();
        try (var reader = new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8))) {
            for (String row; (row=reader.readLine())!=null;) {
                var cells=row.split("\t",-1);
                if (cells.length!=4 || result.putIfAbsent(cells[0],new Variant(
                        Identifier.fromNamespaceAndPath(DisplayShaderLayout.NAMESPACE,"core/"+cells[1]),cells[2],cells[3]))!=null)
                    throw new IOException("Invalid offline world fog catalogue entry");
            }
            if(result.isEmpty()) throw new IOException("Empty offline world fog catalogue");
            return Map.copyOf(result);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
