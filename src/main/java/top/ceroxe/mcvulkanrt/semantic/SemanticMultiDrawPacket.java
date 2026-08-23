package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;

/** Immutable representation of one physical multi-draw command and all child draw facts. */
public record SemanticMultiDrawPacket(List<SemanticDrawPacket> draws) {
    public SemanticMultiDrawPacket {
        draws = List.copyOf(Objects.requireNonNull(draws, "draws"));
        draws.forEach(Objects::requireNonNull);
    }
}
