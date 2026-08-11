package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

/**
 * Immutable render intermediate representation shared by capture, replay, and renderer adapters.
 *
 * <p>The IR deliberately contains resolved bytes and revisions, not Minecraft object references.
 * That makes the ownership boundary explicit: Minecraft owns production, while every downstream
 * stage owns only this bounded snapshot. No GPU readback or live-world lookup is allowed here.
 */
public record RtRenderIr(
        long frameSequence,
        long sceneRevision,
        RtRenderIrCamera camera,
        List<RtRenderIrSection> sections
) {
    public static final int MAX_SECTIONS = 16_384;

    public RtRenderIr {
        if (frameSequence < 0L) {
            throw new IllegalArgumentException("frameSequence must be non-negative");
        }
        if (sceneRevision < 0L) {
            throw new IllegalArgumentException("sceneRevision must be non-negative");
        }
        camera = Objects.requireNonNull(camera, "camera");
        sections = List.copyOf(Objects.requireNonNull(sections, "sections"));
        if (sections.size() > MAX_SECTIONS) {
            throw new IllegalArgumentException("section count exceeds bounded IR limit");
        }
    }

    public long totalBytes() {
        long total = 0L;
        for (RtRenderIrSection section : sections) {
            total = Math.addExact(total, section.totalBytes());
        }
        return total;
    }

    /** Returns the immutable section publication; callers cannot mutate it through this accessor. */
    public List<RtRenderIrSection> sections() {
        return sections;
    }

    /** Defensive helper used by replay adapters when they need a stable byte view. */
    static ByteBuffer readOnlyDuplicate(ByteBuffer source) {
        ByteBuffer duplicate = source.asReadOnlyBuffer();
        // Preserve the producer order when exposing a safe replay view.
        return duplicate.order(source.order());
    }
}
