package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Attachment and render-area semantics established when a render pass begins. */
public record RenderPassState(String label, List<ColorAttachment> colorAttachments,
        Optional<DepthAttachment> depthAttachment, RenderArea area) {
    public RenderPassState {
        Objects.requireNonNull(label, "label");
        colorAttachments = List.copyOf(Objects.requireNonNull(colorAttachments, "colorAttachments"));
        depthAttachment = Objects.requireNonNull(depthAttachment, "depthAttachment");
        Objects.requireNonNull(area, "area");
        if (colorAttachments.size() > 8) throw new IllegalArgumentException("Too many color attachments");
        colorAttachments.forEach(attachment -> Objects.requireNonNull(attachment, "colorAttachment"));
    }

    public record ColorAttachment(Optional<SemanticResourceId> textureView, boolean clear, float red,
            float green, float blue, float alpha) {
        public ColorAttachment {
            textureView = Objects.requireNonNull(textureView, "textureView");
            if (!Float.isFinite(red) || !Float.isFinite(green) || !Float.isFinite(blue)
                    || !Float.isFinite(alpha)) {
                throw new IllegalArgumentException("Color clear value must be finite");
            }
            if (textureView.isEmpty() && clear) {
                throw new IllegalArgumentException("Unused color attachment cannot be cleared");
            }
        }

        public static ColorAttachment unused() {
            return new ColorAttachment(Optional.empty(), false, 0.0f, 0.0f, 0.0f, 0.0f);
        }
    }

    public record DepthAttachment(SemanticResourceId textureView, boolean clear, double depth) {
        public DepthAttachment {
            Objects.requireNonNull(textureView, "textureView");
            if (!Double.isFinite(depth)) throw new IllegalArgumentException("Depth clear value must be finite");
        }
    }

    public record RenderArea(int x, int y, int width, int height) {
        public RenderArea {
            if (x < 0 || y < 0 || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid render area");
            }
        }
    }
}
