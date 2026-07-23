package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;

import java.util.Objects;

/** Immutable ticket plus its exact CFR source generation and scheduling priority. */
public record McSectionCompileRequest<S>(
        McSectionCompileTicket ticket,
        S source,
        boolean interactive
) {
    public McSectionCompileRequest {
        ticket = Objects.requireNonNull(ticket, "ticket");
        source = Objects.requireNonNull(source, "source");
    }
}
