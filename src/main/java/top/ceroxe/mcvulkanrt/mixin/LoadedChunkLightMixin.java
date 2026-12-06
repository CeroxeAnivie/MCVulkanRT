package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.mcvulkanrt.terrain.LoadedColumnMarks;

@Mixin(ClientPacketListener.class)
abstract class LoadedChunkLightMixin {
    @Shadow private ClientLevel level;

    @Redirect(method = "enableChunkLight", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientLevel;setSectionRangeDirty(IIIIII)V"))
    private void mcvulkanrt$markInstalledColumn(ClientLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
        ((LoadedColumnMarks.Owner)level).mcvulkanrt$markLoadedRange(x0,y0,z0,x1,y1,z1);
    }

    @Inject(method = "handleForgetLevelChunk", at = @At("TAIL"))
    private void mcvulkanrt$retireColumnLights(ClientboundForgetLevelChunkPacket packet, CallbackInfo ci) {
        ClientBlockLights.forgetColumn(level,packet.pos());
    }
}
