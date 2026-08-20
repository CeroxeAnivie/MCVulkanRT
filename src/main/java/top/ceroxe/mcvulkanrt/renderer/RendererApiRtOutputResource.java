package top.ceroxe.mcvulkanrt.renderer;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.TextureAspect;
import top.ceroxe.rt.renderer.api.TextureDimension;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.TextureResource;
import top.ceroxe.rt.renderer.api.TextureSubresourceRange;
import top.ceroxe.rt.renderer.api.TextureUsage;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.TextureViewDimension;

/** Creates the provider-owned storage image used by one composed RT frame. */
public final class RendererApiRtOutputResource {
    private RendererApiRtOutputResource() {
    }

    public static Output create(long resourceId, int width, int height, FrameOutputFormat format,
            long resourceRevision) {
        if (resourceId < 0L || width <= 0 || height <= 0 || resourceRevision < 0L) {
            throw new IllegalArgumentException("invalid RT output resource metadata");
        }
        Objects.requireNonNull(format, "format");
        TextureFormat textureFormat = format == FrameOutputFormat.SDR_RGBA8
                ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA16_FLOAT;
        TextureResource texture = new TextureResource(new RenderResourceId(resourceId), ResourceVersion.initial(),
                TextureDimension.TEXTURE_2D, width, height, 1, 1, 1, 1, textureFormat,
                // The generic RT binding validator requires a concrete local write before an
                // uninitialized storage image can be bound.  The frame assembler supplies an
                // exact clear in the same command transaction before TraceRays.
                EnumSet.of(TextureUsage.STORAGE_READ_WRITE, TextureUsage.COPY_SOURCE,
                        TextureUsage.COPY_DESTINATION));
        TextureView view = new TextureView(texture, TextureViewDimension.TEXTURE_2D,
                new TextureSubresourceRange(TextureAspect.COLOR, 0, 1, 0, 1));
        RenderResourceTransaction transaction = new RenderResourceTransaction(resourceRevision,
                List.of(), List.of(texture), List.of());
        return new Output(texture, view, transaction);
    }

    public record Output(TextureResource texture, TextureView view, RenderResourceTransaction transaction) {
        public Output {
            texture = Objects.requireNonNull(texture, "texture");
            view = Objects.requireNonNull(view, "view");
            transaction = Objects.requireNonNull(transaction, "transaction");
            if (!view.texture().equals(texture)) throw new IllegalArgumentException("output view uses another texture");
        }
    }
}
