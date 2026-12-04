package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.CrashReport;
import net.minecraft.TracingExecutor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.SectionBufferBuilderPool;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult;
import net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.terrain.ChunkBuildDispatch;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateDeadline;

@Mixin(SectionRenderDispatcher.class)
abstract class ChunkBuildDispatchMixin implements ChunkUpdateDeadline.Dispatcher {
    @Shadow @Final private SectionTaskDynamicQueue queue;
    @Shadow @Final private SectionBufferBuilderPool bufferPool;
    @Shadow @Final private SectionBufferBuilderPack fixedBuffers;
    @Shadow @Final private TracingExecutor executor;
    @Shadow @Final private AtomicReference<Vec3> cameraPosition;
    @Shadow private volatile boolean closed;
    @Shadow public abstract void lock();
    @Shadow public abstract void unlock();
    @Shadow public abstract void uploadTerrainBuffersToGpu();
    @Unique private ChunkBuildDispatch<SectionBufferBuilderPack> mcvulkanrt$buildDispatch;
    @Unique private final ArrayDeque<SectionTask> mcvulkanrt$urgent = new ArrayDeque<>();
    @Unique private final ArrayList<SectionTask> mcvulkanrt$deadlineBuilds = new ArrayList<>();
    @Unique private boolean mcvulkanrt$uploadAllLayers;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void createBuildDispatch(CallbackInfo ci) {
        mcvulkanrt$buildDispatch = new ChunkBuildDispatch<>(executor, bufferPool::acquire, bufferPool::release,
                this::mcvulkanrt$buildNext, () -> !closed, this::mcvulkanrt$queueSize, bufferPool::getFreeBufferCount,
                RenderSettings.CHUNK_BUILD_THREADS::value);
    }

    @Unique private int mcvulkanrt$queueSize() {
        synchronized (queue) { return queue.size() + mcvulkanrt$urgent.size(); }
    }

    @Inject(method = "schedule", at = @At("HEAD"), cancellable = true)
    private void enqueueBuild(SectionTask task, CallbackInfo ci) {
        ci.cancel();
        synchronized (queue) {
            if (closed) {
                task.cancel();
                return;
            }
            queue.add(task);
        }
        mcvulkanrt$buildDispatch.request();
    }

    @Unique private void mcvulkanrt$buildNext(SectionBufferBuilderPack buffers) {
        SectionTask task;
        synchronized (queue) {
            if (closed) return;
            task = mcvulkanrt$urgent.pollFirst();
            if (task == null) task = queue.poll(cameraPosition.get());
        }
        if (task != null) mcvulkanrt$runBuild(task, buffers);
    }

    @Unique private void mcvulkanrt$runBuild(SectionTask task, SectionBufferBuilderPack buffers) {
        var state = (SectionTaskAccess) task;
        var deadline = ((ChunkUpdateDeadline.Task) task).mcvulkanrt$deadline();
        if (state.mcvulkanrt$cancelled().get() || state.mcvulkanrt$completed().get()) {
            if (deadline != null) deadline.complete();
            return;
        }
        boolean success = false;
        try {
            success = task.doTask(buffers) == SectionTaskResult.SUCCESSFUL;
        } catch (Exception failure) {
            Minecraft.getInstance().delayCrash(CrashReport.forThrowable(failure, "Building terrain section"));
        } finally {
            state.mcvulkanrt$completed().set(true);
            if (deadline != null) deadline.complete();
            if (success) buffers.clearAll();
            else buffers.discardAll();
        }
    }

    @Override public void mcvulkanrt$scheduleDeadlineBuild(RenderSection section, RenderSectionRegion region) {
        if (closed) return;
        var task = ((SectionBuildAccess) section).mcvulkanrt$createCompileTask(region);
        ((ChunkUpdateDeadline.Task) task).mcvulkanrt$deadline(new ChunkUpdateDeadline());
        mcvulkanrt$deadlineBuilds.add(task);
        synchronized (queue) { mcvulkanrt$urgent.addLast(task); }
        mcvulkanrt$buildDispatch.request();
    }

    @Override public void mcvulkanrt$finishDeadlineBuilds() {
        if (mcvulkanrt$deadlineBuilds.isEmpty()) return;
        mcvulkanrt$uploadAllLayers = true;
        try {
            for (var task : mcvulkanrt$deadlineBuilds) {
                boolean queued;
                synchronized (queue) { queued = mcvulkanrt$urgent.remove(task); }
                // Take jobs which still have no worker. A job already running can request
                // a staging upload while the render thread waits for it to finish.
                if (queued) mcvulkanrt$runBuild(task, fixedBuffers);
                ((ChunkUpdateDeadline.Task) task).mcvulkanrt$deadline().await(this::mcvulkanrt$uploadDeadlineMeshes);
            }
            lock();
            try {
                for (var task : mcvulkanrt$deadlineBuilds) {
                    ((ChunkUpdateDeadline.Task) task).mcvulkanrt$deadline().publishEmptyMesh();
                }
                uploadTerrainBuffersToGpu();
            } finally {
                unlock();
            }
        } finally {
            mcvulkanrt$deadlineBuilds.clear();
            mcvulkanrt$uploadAllLayers = false;
        }
    }

    @Unique private void mcvulkanrt$uploadDeadlineMeshes() {
        lock();
        try {
            uploadTerrainBuffersToGpu();
        } finally {
            unlock();
        }
    }

    @ModifyExpressionValue(method = "uploadTerrainBuffersToGpu", at = @At(value = "INVOKE", ordinal = 0, target =
            "Lcom/mojang/blaze3d/vertex/UberGpuBuffer;uploadStagedAllocations(Lcom/mojang/blaze3d/systems/GpuDevice;Lcom/mojang/blaze3d/vertex/StagingBuffer$Uploader;)Z"))
    private boolean honorDeadlineAcrossAllLayers(boolean resized) {
        return resized && !mcvulkanrt$uploadAllLayers;
    }

    @Inject(method = "clearCompileQueue", at = @At("HEAD"))
    private void clearDeadlineQueue(CallbackInfo ci) {
        synchronized (queue) {
            mcvulkanrt$deadlineBuilds.forEach(SectionTask::cancel);
            mcvulkanrt$urgent.clear();
        }
        mcvulkanrt$deadlineBuilds.clear();
    }

    @Inject(method = "uploadTerrainBuffersToGpu", at = @At("RETURN"))
    private void checkBuildBacklog(CallbackInfo ci) {
        // Also pick up a hot limit increase or buffers returned by the previous world.
        mcvulkanrt$buildDispatch.request();
    }
}
