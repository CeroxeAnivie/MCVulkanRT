package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Captures the manager-owned cross-section callback that Fabric does not expose publicly. */
@Mixin(targets = "net.minecraft.client.multiplayer.ClientLevel$EntityCallbacks")
abstract class ClientLevelEntityCallbacksMixin {
    @Inject(method = "onSectionChange(Lnet/minecraft/world/entity/Entity;)V", at = @At("RETURN"))
    private void mcvulkanrt$afterSectionChange(Entity entity, CallbackInfo callback) {
        long section = SectionPos.asLong(
                SectionPos.blockToSectionCoord(entity.getBlockX()),
                SectionPos.blockToSectionCoord(entity.getBlockY()),
                SectionPos.blockToSectionCoord(entity.getBlockZ())
        );
        McAuthorityObservers.emit(
                McAuthorityEventType.ENTITY_SECTION_CHANGED,
                0,
                entity.getId(),
                section,
                entity.getUUID().getMostSignificantBits(),
                entity.getUUID().getLeastSignificantBits(),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
