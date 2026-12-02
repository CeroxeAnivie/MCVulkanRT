package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.util.Mth;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.SectionUniformSlices;
import top.ceroxe.mcvulkanrt.bridge.SectionUniformBatch;

@Mixin(DynamicUniformStorage.class)
abstract class SectionUniformStorageMixin implements SectionUniformBatch.Writer {
    @Shadow @Final private static Logger LOGGER;
    @Shadow private MappableRingBuffer ringBuffer;
    @Shadow @Final private int blockSize;
    @Shadow private int nextBlock;
    @Shadow private int capacity;
    @Shadow @Final private String label;
    @Shadow protected abstract void resizeBuffers(int capacity);
    @Shadow private DynamicUniformStorage.DynamicUniform lastUniform;
    @Unique private SectionUniformSlices mcvulkanrt$sectionSlices;

    @Override public GpuBufferSlice[] mcvulkanrt$writeSections(SectionUniformBatch batch) {
        int count = batch.size();
        if (count == 0) return new GpuBufferSlice[0];
        // Match writeUniforms' resize/reset and ring-fence lifecycle, including same-frame batches.
        if (nextBlock + count > capacity) {
            int grown = Mth.smallestEncompassingPowerOfTwo(Math.max(capacity + 1, count));
            LOGGER.info("Resizing {}, capacity limit of {} reached during a single frame. New capacity will be {}.",
                    label, capacity, grown);
            resizeBuffers(grown);
        }
        var result = new GpuBufferSlice[count];
        if (mcvulkanrt$sectionSlices == null) mcvulkanrt$sectionSlices = new SectionUniformSlices();
        mcvulkanrt$sectionSlices.write(ringBuffer.currentBuffer(), nextBlock, blockSize, batch, result);
        nextBlock += count;
        lastUniform = batch.lastUniform();
        return result;
    }

    // At this point MC has handled empty batches and capacity growth, and allocated
    // a fresh result array. currentBuffer() waits on this physical buffer's fence.
    @Inject(method = "writeUniforms", at = @At(value = "INVOKE", ordinal = 0, target =
            "Lnet/minecraft/client/renderer/MappableRingBuffer;currentBuffer()Lcom/mojang/blaze3d/buffers/GpuBuffer;"),
            cancellable = true, require = 1, allow = 1)
    private void writeSections(DynamicUniformStorage.DynamicUniform[] batch, CallbackInfoReturnable<GpuBufferSlice[]> cir,
            @Local GpuBufferSlice[] result) {
        if (!(batch instanceof ChunkSectionInfo[] sections)) return;
        if (mcvulkanrt$sectionSlices == null) mcvulkanrt$sectionSlices = new SectionUniformSlices();
        mcvulkanrt$sectionSlices.write(ringBuffer.currentBuffer(), nextBlock, blockSize, sections, result);
        nextBlock += sections.length;
        lastUniform = sections[sections.length - 1];
        cir.setReturnValue(result);
    }

    @Inject(method = {"resizeBuffers", "close"}, at = @At("HEAD"))
    private void retireSlotDescriptors(CallbackInfo ci) { mcvulkanrt$sectionSlices = null; }
}
