package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityLightTickets;

/** Binds packet enqueue and successful Runnable completion to one stable G4 light ticket. */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
    @Shadow
    private ClientLevel level;

    @Inject(
            method = "handleLevelChunkWithLight",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$beginFullChunkLight(
            ClientboundLevelChunkWithLightPacket packet,
            CallbackInfo callback
    ) {
        McAuthorityLightTickets.beginFullChunk(
                packet.getX(), packet.getZ(), packet.getLightData(),
                level.getChunkSource().getLightEngine().getMinLightSection()
        );
    }

    @ModifyArg(
            method = "handleLevelChunkWithLight",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"
            ),
            index = 0
    )
    private Runnable mcvulkanrt$wrapFullChunkLight(Runnable update) {
        return McAuthorityLightTickets.wrapFullChunk(update);
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("RETURN"))
    private void mcvulkanrt$endFullChunkLight(
            ClientboundLevelChunkWithLightPacket packet,
            CallbackInfo callback
    ) {
        McAuthorityLightTickets.end();
    }

    @Inject(
            method = "handleLightUpdatePacket",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$beginIncrementalLight(
            ClientboundLightUpdatePacket packet,
            CallbackInfo callback
    ) {
        McAuthorityLightTickets.beginIncremental(
                packet.getX(), packet.getZ(), packet.getLightData(),
                level.getChunkSource().getLightEngine().getMinLightSection()
        );
    }

    @ModifyArg(
            method = "handleLightUpdatePacket",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"
            ),
            index = 0
    )
    private Runnable mcvulkanrt$wrapIncrementalLight(Runnable update) {
        return McAuthorityLightTickets.wrapIncremental(update);
    }

    @Inject(method = "handleLightUpdatePacket", at = @At("RETURN"))
    private void mcvulkanrt$endIncrementalLight(
            ClientboundLightUpdatePacket packet,
            CallbackInfo callback
    ) {
        McAuthorityLightTickets.end();
    }
}
