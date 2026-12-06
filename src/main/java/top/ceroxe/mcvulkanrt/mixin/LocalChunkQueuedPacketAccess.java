package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public interface LocalChunkQueuedPacketAccess {
    @Accessor("listener") PacketListener mcvulkanrt$listener();
    @Accessor("packet") Packet<?> mcvulkanrt$packet();
}
