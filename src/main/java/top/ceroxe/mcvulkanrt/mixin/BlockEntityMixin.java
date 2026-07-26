package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Observes successful client BlockEntity content replacement at the owning object. */
@Mixin(BlockEntity.class)
abstract class BlockEntityMixin {
    @Shadow
    public abstract net.minecraft.world.level.Level getLevel();

    @Inject(method = "loadWithComponents", at = @At("RETURN"))
    private void mcvulkanrt$afterContentChanged(ValueInput input, CallbackInfo callback) {
        if (!(getLevel() instanceof ClientLevel)) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.BLOCK_ENTITY_CONTENT_CHANGED,
                0,
                ((BlockEntity) (Object) this).getBlockPos().asLong(),
                0L,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
