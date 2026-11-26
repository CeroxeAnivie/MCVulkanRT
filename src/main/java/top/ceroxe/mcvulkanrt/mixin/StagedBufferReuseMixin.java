package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import java.util.IdentityHashMap;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep a small spare set after the native pool has fenced this frame's used buffers. */
@Mixin(targets="net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool")
abstract class StagedBufferReuseMixin {
    @Shadow @Final private List<GpuBuffer> available;
    @Unique private final IdentityHashMap<GpuBuffer,Long> mcvulkanrt$spares=new IdentityHashMap<>();
    @Unique private long mcvulkanrt$frame;

    @Inject(method="endFrame",at=@At(value="INVOKE",target="Ljava/util/List;isEmpty()Z",ordinal=1),cancellable=true)
    private void keepCompletedSpares(CallbackInfo ci){
        if(Boolean.getBoolean("mcvulkanrt.disableStagedBufferReuse"))return;
        long frame=++mcvulkanrt$frame,bytes=0;
        // Only 'available' buffers are retained: vanilla already verified their GPU fences.
        // Never reuse buffers from usedThisFrame or pendingRecycle ahead of their fences.
        mcvulkanrt$spares.keySet().removeIf(buffer->!available.contains(buffer));
        var it=available.iterator();
        while(it.hasNext()){
            var buffer=it.next();long since=mcvulkanrt$spares.computeIfAbsent(buffer,ignored->frame);
            if(frame-since>=8||bytes+buffer.size()>4L*1024*1024){buffer.close();it.remove();mcvulkanrt$spares.remove(buffer);}
            else bytes+=buffer.size();
        }
        ci.cancel();
    }

    @Inject(method="close",at=@At("RETURN"))
    private void clearReferences(CallbackInfo ci){mcvulkanrt$spares.clear();}
}
