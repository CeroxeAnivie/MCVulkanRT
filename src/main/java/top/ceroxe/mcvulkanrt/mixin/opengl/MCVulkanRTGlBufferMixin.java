package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.capture.BorrowedBufferMappingState;

/**
 * The persistence flag lives on GlBuffer, while the writable map hook lives
 * on GlBuffer.Direct. Keep the lifetime fact at its declaring class so the
 * Direct mixin does not rely on an invalid superclass field shadow.
 */
@Mixin(value = GlBuffer.class, remap = false)
public abstract class MCVulkanRTGlBufferMixin implements BorrowedBufferMappingState {
    @Shadow @Final protected boolean canPersistentMap;

    @Override
    public boolean mcvulkanrt$isPersistentMapping() {
        return canPersistentMap;
    }
}
