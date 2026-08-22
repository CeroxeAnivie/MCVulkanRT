package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;
import java.util.List;

/** Complete semantic description of one indirect draw packet. */
public record SemanticIndirectDrawPacket(SemanticDrawPacket state, SemanticResourceId commandBuffer,
        long offset, int drawCount, List<SemanticDrawPacket> decodedDraws) {
    public SemanticIndirectDrawPacket(SemanticDrawPacket state, SemanticResourceId commandBuffer,
            long offset, int drawCount) {
        this(state, commandBuffer, offset, drawCount, List.of());
    }

    public SemanticIndirectDrawPacket {
        state = Objects.requireNonNull(state, "state");
        Objects.requireNonNull(commandBuffer, "commandBuffer");
        if (offset < 0L || drawCount < 0) throw new IllegalArgumentException("invalid semantic indirect draw");
        Math.addExact(offset, Math.multiplyExact((long) drawCount,
                state.indexed() ? 20L : 16L));
        decodedDraws = List.copyOf(Objects.requireNonNull(decodedDraws, "decodedDraws"));
        if (decodedDraws.size() > drawCount) throw new IllegalArgumentException("too many decoded indirect draws");
        decodedDraws.forEach(Objects::requireNonNull);
    }

    public SemanticIndirectDrawPacket withDecodedDraws(List<SemanticDrawPacket> value) {
        return new SemanticIndirectDrawPacket(state, commandBuffer, offset, drawCount, value);
    }
}
