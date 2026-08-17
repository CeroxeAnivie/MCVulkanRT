package top.ceroxe.mcvulkanrt.semantic;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded content interning for immutable pipeline semantics.
 *
 * <p>Equality is structural. A new source wrapper describing existing state
 * therefore resolves to the already-owned value and cannot create a downstream
 * material or pipeline rebuild.</p>
 */
public final class SemanticStateCatalog {
    private final int maximumPipelines;
    private final Map<PipelineState, PipelineState> pipelines = new HashMap<>();
    private long requests;
    private long equivalentHits;

    public SemanticStateCatalog(int maximumPipelines) {
        if (maximumPipelines <= 0) throw new IllegalArgumentException("Pipeline capacity must be positive");
        this.maximumPipelines = maximumPipelines;
    }

    public PipelineState intern(PipelineState candidate) {
        Objects.requireNonNull(candidate, "candidate");
        ++requests;
        PipelineState existing = pipelines.get(candidate);
        if (existing != null) {
            ++equivalentHits;
            return existing;
        }
        if (pipelines.size() >= maximumPipelines) {
            throw new IllegalStateException("Semantic pipeline capacity exceeded: " + maximumPipelines);
        }
        pipelines.put(candidate, candidate);
        return candidate;
    }

    /**
     * Drops pipeline states at Minecraft's real compiled-pipeline invalidation
     * boundary. Keeping them across a resource reload would retain obsolete
     * shader assets until the arbitrary capacity is exhausted.
     */
    public void clear() {
        pipelines.clear();
    }

    public State state() {
        return new State(pipelines.size(), maximumPipelines, requests, equivalentHits);
    }

    public record State(int pipelines, int maximumPipelines, long requests, long equivalentHits) {
        public State {
            if (pipelines < 0 || pipelines > maximumPipelines || requests < 0L || equivalentHits < 0L
                    || equivalentHits > requests) {
                throw new IllegalArgumentException("Invalid semantic state catalog accounting");
            }
        }

        public boolean bounded() {
            return pipelines <= maximumPipelines;
        }
    }
}
