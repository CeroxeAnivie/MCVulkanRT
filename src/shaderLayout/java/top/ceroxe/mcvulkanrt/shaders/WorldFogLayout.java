package top.ceroxe.mcvulkanrt.shaders;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

public final class WorldFogLayout {
    public static final String INDEX = "assets/mcvulkanrt/shaders/precompiled/world-fog.tsv";
    private WorldFogLayout() {}

    public static List<String> attributes(RenderPipeline pipeline) {
        var names = new ArrayList<String>();
        for (var format : pipeline.getVertexFormatBindings()) {
            if (format != null) for (var attribute : format.getElements()) names.add(attribute.name());
        }
        return names;
    }

    public static String key(RenderPipeline p) {
        return p.getVertexShader() + "|" + p.getFragmentShader() + "|" + new TreeMap<>(p.getShaderDefines().values())
                + "|" + new TreeSet<>(p.getShaderDefines().flags()) + "|" + String.join(",", attributes(p));
    }

    public static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
