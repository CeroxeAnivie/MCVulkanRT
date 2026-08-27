package top.ceroxe.mcvulkanrt.capture;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.lwjgl.PointerBuffer;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;

/**
 * Zero-copy, synchronous terminal-submission observer.
 *
 * <p>Every argument is borrowed from the active Minecraft call. Implementors
 * may inspect or synchronously promote content into independently owned data,
 * but must never retain an argument after the callback returns.</p>
 */
public interface BorrowedSubmissionObserver {
    BorrowedSubmissionObserver NOOP = new BorrowedSubmissionObserver() {
    };

    default void bufferCreated(GpuBuffer buffer, int usage, long size, ByteBuffer initialData) {
    }

    default void textureCreated(GpuTexture texture, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels) {
    }

    default void textureViewCreated(GpuTextureView view, GpuTexture texture, int baseMipLevel, int mipLevels) {
    }

    default void samplerCreated(GpuSampler sampler, AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
    }

    default void queryPoolCreated(GpuQueryPool pool, int size) {
    }

    default void transientSliceAllocated(GpuBufferSlice slice, boolean cpuMapped) {
    }

    /**
     * Reports a fallback allocator's backing buffer. The fallback path creates
     * this {@link GpuBuffer} below {@code GlDevice.createBuffer}, so it cannot
     * be observed by the normal persistent-buffer creation hook. It remains a
     * live handle until the allocator rotates and closes the backing block.
     */
    default void transientBackingCreated(GpuBuffer buffer, int usage, long size) {
    }

    default void transientUploaded(List<ByteBuffer> sources, GpuBufferSlice destination,
            List<GpuBufferSlice> destinations, long alignment) {
    }

    default void resourceClosed(Object resource, CaptureResourceKind kind) {
    }

    default void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data) {
    }

    /**
     * Carries the lifetime fact for a writable mapping.  Implementations may
     * retain a read-through lease only when the native mapping survives view
     * close; otherwise the callback must promote the bounded committed range
     * or reject it.
     */
    default void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data, boolean persistent) {
        mappedBufferCommitted(slice, data);
    }

    default void renderPassCreated(RenderPassDescriptor descriptor, BorrowedRenderPassView pass) {
    }

    default void renderPassEnded() {
    }

    default void shaderExecutablePrepared(Identifier shader, ShaderType type, ShaderDefines defines,
            String source) {
    }

    default void pipelineExecutablePrepared(RenderPipeline pipeline, int programId) {
    }

    /** Complete linked-program ABI captured after GL layout setup. */
    default void shaderInterfaceLinked(int programId, SemanticShaderInterface shaderInterface) {
    }

    default void pipelineCacheCleared() {
    }

    default void pipelineBound(BorrowedRenderPassView pass, RenderPipeline pipeline) {
    }

    default void textureBound(BorrowedRenderPassView pass, String name, GpuTextureView textureView,
            GpuSampler sampler) {
    }

    default void uniformBufferBound(BorrowedRenderPassView pass, String name, GpuBuffer value) {
    }

    default void uniformSliceBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
    }

    default void vertexBufferBound(BorrowedRenderPassView pass, int slot, GpuBufferSlice value) {
    }

    default void indexBufferBound(BorrowedRenderPassView pass, GpuBuffer value, IndexType indexType) {
    }

    default void scissorChanged(BorrowedRenderPassView pass, boolean enabled, int x, int y, int width,
            int height) {
    }

    default void clearColor(GpuTexture texture, Vector4fc color) {
    }

    default void clearColorAndDepth(GpuTexture colorTexture, Vector4fc color, GpuTexture depthTexture,
            double depth, boolean regional, int x, int y, int width, int height) {
    }

    default void clearDepth(GpuTexture texture, double depth) {
    }

    default void bufferWritten(GpuBufferSlice destination, ByteBuffer source) {
    }

    default void bufferCopied(GpuBufferSlice source, ByteBuffer sourceMappedMemory, GpuBufferSlice destination) {
    }

    default void textureWritten(GpuTexture destination, ByteBuffer source, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height) {
    }

    /**
     * Same physical upload as {@link #textureWritten}, with the source origin
     * retained for high-observation diagnosis. Implementations that do not need
     * the distinction receive the ordinary callback exactly once.
     */
    default void textureWrittenFromNativeImage(GpuTexture destination, ByteBuffer source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY, int width, int height) {
        textureWritten(destination, source, mipLevel, depthOrLayer, destinationX, destinationY, width, height);
    }

    default void bufferCopiedToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, GpuTexture destination, int destinationX, int destinationY, int copyWidth,
            int copyHeight, int mipLevel, int arrayLayer) {
    }

    default void textureCopiedToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback,
            int mipLevel, int x, int y, int width, int height) {
    }

    default void textureCopied(GpuTexture source, GpuTexture destination, int mipLevel, int destinationX,
            int destinationY, int sourceX, int sourceY, int width, int height) {
    }

    default void dynamicUniformBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
    }

    default void directDraw(BorrowedRenderPassView pass, int baseVertex, int firstIndex, int count,
            IndexType indexType, int instanceCount, int firstInstance) {
    }

    default void multiDraw(BorrowedRenderPassView pass, IndexType indexType, PointerBuffer firstIndexOffsets,
            IntBuffer counts, IntBuffer vertexOffsets, int drawCount) {
    }

    default void indirectDraw(BorrowedRenderPassView pass, IndexType indexType, GpuBuffer commands, long offset,
            int drawCount) {
    }

    default void presented(GpuTextureView textureView, int swapchainWidth, int swapchainHeight) {
    }

    default void timestampWritten(GpuQueryPool pool, int index) {
    }

    default void fenceCreated(Object fence) {
    }

    default void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
    }

    default void submitted(long submitIndex) {
    }

    default void resourceOwnerClosed(Object owner, CaptureResourceKind kind) {
    }
}
