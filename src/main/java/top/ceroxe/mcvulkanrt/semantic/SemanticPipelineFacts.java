package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;

/**
 * Structured fixed-function pipeline facts.  Keeping these as fields rather
 * than a debug string lets the independent oracle compare every state value.
 */
public record SemanticPipelineFacts(String location, String vertexShader, String fragmentShader,
        String topology, boolean cull, String polygonMode, String depthTest, boolean depthWrite,
        float depthBiasScale, float depthBiasConstant, SemanticColorTarget[] colorTargets) {
    public SemanticPipelineFacts {
        colorTargets = colorTargets == null ? new SemanticColorTarget[0] : colorTargets.clone();
    }

    public boolean complete() {
        if (location == null || location.isBlank() || vertexShader == null || vertexShader.isBlank()
                || fragmentShader == null || fragmentShader.isBlank() || topology == null || topology.isBlank()
                || polygonMode == null || polygonMode.isBlank() || depthTest == null || depthTest.isBlank()
                || !Float.isFinite(depthBiasScale) || !Float.isFinite(depthBiasConstant)
                || colorTargets.length > 8) return false;
        for (SemanticColorTarget target : colorTargets) if (target == null || !target.complete()) return false;
        return true;
    }

    @Override public SemanticColorTarget[] colorTargets() { return colorTargets.clone(); }

    public long stableHash() {
        long value = location.hashCode() ^ vertexShader.hashCode() ^ fragmentShader.hashCode()
                ^ topology.hashCode() ^ polygonMode.hashCode() ^ depthTest.hashCode()
                ^ (cull ? 1L : 0L) ^ (depthWrite ? 2L : 0L)
                ^ Float.floatToRawIntBits(depthBiasScale) ^ ((long) Float.floatToRawIntBits(depthBiasConstant) << 32);
        value ^= Arrays.hashCode(colorTargets);
        return value ^ (value >>> 29);
    }
}
