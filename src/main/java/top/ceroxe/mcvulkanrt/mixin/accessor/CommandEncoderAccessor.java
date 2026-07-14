package top.ceroxe.mcvulkanrt.mixin.accessor;

import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the active backend so same-device RT work can join its frame submit. */
@Mixin(value = CommandEncoder.class, remap = false)
public interface CommandEncoderAccessor {
    @Accessor("backend")
    CommandEncoderBackend mcvulkanrt$backend();
}
