package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/**
 * Structured fixed-function pipeline facts.  Keeping these as fields rather
 * than a debug string lets the independent oracle compare every state value.
 */
public record SemanticPipelineFacts(String location, String vertexShader, String fragmentShader,
        String topology, boolean cull, String polygonMode, String depthTest, boolean depthWrite,
        float depthBiasScale, float depthBiasConstant, SemanticColorTarget[] colorTargets,
        String frontFace, String stencil, int sampleCount, boolean alphaToCoverage,
        boolean sampleShading, boolean rasterStateKnown) {
    /** Compatibility constructor for fixtures written before the complete raster contract. */
    public SemanticPipelineFacts(String location, String vertexShader, String fragmentShader,
            String topology, boolean cull, String polygonMode, String depthTest, boolean depthWrite,
            float depthBiasScale, float depthBiasConstant, SemanticColorTarget[] colorTargets) {
        this(location, vertexShader, fragmentShader, topology, cull, polygonMode, depthTest, depthWrite,
                depthBiasScale, depthBiasConstant, colorTargets, "COUNTER_CLOCKWISE", "DISABLED", 1,
                false, false, true);
    }
    public SemanticPipelineFacts {
        colorTargets = colorTargets == null ? new SemanticColorTarget[0] : colorTargets.clone();
    }

    public boolean complete() {
        if (location == null || location.isBlank() || vertexShader == null || vertexShader.isBlank()
                || fragmentShader == null || fragmentShader.isBlank() || topology == null || topology.isBlank()
                || polygonMode == null || polygonMode.isBlank() || depthTest == null || depthTest.isBlank()
                || !Float.isFinite(depthBiasScale) || !Float.isFinite(depthBiasConstant)
                || colorTargets.length > 8 || !rasterStateKnown
                || frontFace == null || !(frontFace.equals("CLOCKWISE") || frontFace.equals("COUNTER_CLOCKWISE"))
                || stencil == null || stencil.isBlank() || stencil.equals("UNKNOWN")
                || sampleCount <= 0 || sampleCount > 64 || (sampleShading && sampleCount == 1)) return false;
        for (SemanticColorTarget target : colorTargets) if (target == null || !target.complete()) return false;
        return true;
    }

    @Override public SemanticColorTarget[] colorTargets() { return colorTargets.clone(); }

    public long stableHash() {
        long value = location.hashCode() ^ vertexShader.hashCode() ^ fragmentShader.hashCode()
                ^ topology.hashCode() ^ polygonMode.hashCode() ^ depthTest.hashCode()
                ^ (cull ? 1L : 0L) ^ (depthWrite ? 2L : 0L)
                ^ Float.floatToRawIntBits(depthBiasScale) ^ ((long) Float.floatToRawIntBits(depthBiasConstant) << 32);
        value ^= frontFace == null ? 0L : frontFace.hashCode();
        value ^= stencil == null ? 0L : stencil.hashCode();
        value ^= ((long) sampleCount << 17) ^ (alphaToCoverage ? 1L << 7 : 0L)
                ^ (sampleShading ? 1L << 8 : 0L) ^ (rasterStateKnown ? 1L << 9 : 0L);
        value ^= Arrays.hashCode(colorTargets);
        return value ^ (value >>> 29);
    }
}
