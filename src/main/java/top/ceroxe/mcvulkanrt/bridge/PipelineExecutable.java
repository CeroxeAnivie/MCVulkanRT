package top.ceroxe.mcvulkanrt.bridge;

import java.util.Objects;

/**
 * Independently owned shader stage text actually accepted by Minecraft's GL
 * shader cache. This is deliberately separate from a pipeline descriptor:
 * multiple descriptor objects may bind the same compiled GL program.
 */
record PipelineExecutable(String vertexSource, String fragmentSource, int programId) {
    PipelineExecutable {
        Objects.requireNonNull(vertexSource, "vertexSource");
        Objects.requireNonNull(fragmentSource, "fragmentSource");
        if (vertexSource.isBlank() || fragmentSource.isBlank()) {
            throw new IllegalArgumentException("Executable shader stages must not be blank");
        }
        if (programId <= 0) throw new IllegalArgumentException("GL program id must be positive");
    }

    static PipelineExecutable own(String vertexSource, String fragmentSource, int programId) {
        // ShaderSource text can be backed by a reload-owned resource. The semantic layer takes
        // one explicit owned copy only at the physical glShaderSource boundary.
        return new PipelineExecutable(new String(vertexSource.toCharArray()), new String(fragmentSource.toCharArray()), programId);
    }
}
