package top.ceroxe.mcvulkanrt.minecraft.world;

import java.util.Objects;

/**
 * Immutable worker result transported back to the client-thread authority boundary.
 *
 * <p>The payload is deliberately opaque to the mailbox. This keeps Minecraft extraction and
 * renderer-owned snapshot types out of the ordering primitive while the complete compile ticket
 * preserves enough identity to reject stale work deterministically.</p>
 */
public record McCompileCompletion<P>(
        McSectionCompileTicket ticket,
        P payload,
        long completedNanos
) {
    public McCompileCompletion {
        ticket = Objects.requireNonNull(ticket, "ticket");
        payload = Objects.requireNonNull(payload, "payload");
        if (completedNanos < 0L) {
            throw new IllegalArgumentException("completion timestamp must not be negative");
        }
    }
}
