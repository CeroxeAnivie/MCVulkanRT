package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Attachment and render-area semantics established when a render pass begins. */
public record RenderPassState(String label, List<ColorAttachment> colorAttachments,
        Optional<DepthAttachment> depthAttachment, RenderArea area, Viewport viewport) {
    public RenderPassState {
        Objects.requireNonNull(label, "label");
        colorAttachments = List.copyOf(Objects.requireNonNull(colorAttachments, "colorAttachments"));
        depthAttachment = Objects.requireNonNull(depthAttachment, "depthAttachment");
        Objects.requireNonNull(area, "area");
        Objects.requireNonNull(viewport, "viewport");
        if (colorAttachments.size() > 8) throw new IllegalArgumentException("Too many color attachments");
        colorAttachments.forEach(attachment -> Objects.requireNonNull(attachment, "colorAttachment"));
    }

    /**
     * Compatibility constructor for callers that only know a render area. The
     * Minecraft OpenGL path starts its viewport at the origin and uses the
     * area extent only when no attachment-derived viewport was captured.
     */
    public RenderPassState(String label, List<ColorAttachment> colorAttachments,
            Optional<DepthAttachment> depthAttachment, RenderArea area) {
        this(label, colorAttachments, depthAttachment, area,
                new Viewport(0, 0, area.width(), area.height(), 0.0, 1.0));
    }

    public record ColorAttachment(Optional<SemanticResourceId> textureView,
            Optional<AttachmentLifecycle> lifecycle, float red, float green, float blue, float alpha) {
        public ColorAttachment {
            textureView = Objects.requireNonNull(textureView, "textureView");
            lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
            if (!Float.isFinite(red) || !Float.isFinite(green) || !Float.isFinite(blue)
                    || !Float.isFinite(alpha)) {
                throw new IllegalArgumentException("Color clear value must be finite");
            }
            if (textureView.isPresent() != lifecycle.isPresent()) {
                throw new IllegalArgumentException("Color attachment lifecycle does not match its view");
            }
        }

        /** Compatibility constructor for the previously implicit GL lifecycle. */
        public ColorAttachment(Optional<SemanticResourceId> textureView, boolean clear, float red,
                float green, float blue, float alpha) {
            this(textureView, textureView.isPresent()
                    ? Optional.of(AttachmentLifecycle.singleSampledStored(clear)) : Optional.empty(),
                    red, green, blue, alpha);
        }

        public boolean clear() {
            return lifecycle.map(value -> value.loadOperation() == LoadOperation.CLEAR).orElse(false);
        }

        public static ColorAttachment unused() {
            return new ColorAttachment(Optional.empty(), Optional.empty(), 0.0f, 0.0f, 0.0f, 0.0f);
        }
    }

    public record DepthAttachment(SemanticResourceId textureView, AttachmentLifecycle lifecycle, double depth) {
        public DepthAttachment {
            Objects.requireNonNull(textureView, "textureView");
            Objects.requireNonNull(lifecycle, "lifecycle");
            if (!Double.isFinite(depth)) throw new IllegalArgumentException("Depth clear value must be finite");
        }

        /** Compatibility constructor for the previously implicit GL lifecycle. */
        public DepthAttachment(SemanticResourceId textureView, boolean clear, double depth) {
            this(textureView, AttachmentLifecycle.singleSampledStored(clear), depth);
        }

        public boolean clear() {
            return lifecycle.loadOperation() == LoadOperation.CLEAR;
        }
    }

    /**
     * Attachment behaviour is explicit so a backend cannot silently replace a
     * load, store, resolve, or sample decision with a default. Source-specific
     * adapters must construct the lifecycle they actually observed.
     */
    public record AttachmentLifecycle(LoadOperation loadOperation, StoreOperation storeOperation,
            Optional<SemanticResourceId> resolveTextureView, int sampleCount) {
        public AttachmentLifecycle {
            Objects.requireNonNull(loadOperation, "loadOperation");
            Objects.requireNonNull(storeOperation, "storeOperation");
            resolveTextureView = Objects.requireNonNull(resolveTextureView, "resolveTextureView");
            if (sampleCount <= 0 || Integer.bitCount(sampleCount) != 1) {
                throw new IllegalArgumentException("Attachment sample count must be a positive power of two");
            }
            if (resolveTextureView.isPresent() && sampleCount == 1) {
                throw new IllegalArgumentException("A single-sampled attachment cannot have a resolve target");
            }
        }

        public static AttachmentLifecycle singleSampledStored(boolean clear) {
            return new AttachmentLifecycle(clear ? LoadOperation.CLEAR : LoadOperation.LOAD,
                    StoreOperation.STORE, Optional.empty(), 1);
        }
    }

    public enum LoadOperation {
        LOAD,
        CLEAR
    }

    public enum StoreOperation {
        STORE,
        DISCARD
    }

    public record RenderArea(int x, int y, int width, int height) {
        public RenderArea {
            if (x < 0 || y < 0 || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid render area");
            }
        }
    }

    /** Exact viewport state set by the source command encoder for this pass. */
    public record Viewport(int x, int y, int width, int height, double minDepth, double maxDepth) {
        public Viewport {
            if (x < 0 || y < 0 || width < 0 || height < 0 || !Double.isFinite(minDepth)
                    || !Double.isFinite(maxDepth) || minDepth < 0.0 || maxDepth > 1.0 || minDepth > maxDepth) {
                throw new IllegalArgumentException("Invalid viewport");
            }
        }
    }
}
