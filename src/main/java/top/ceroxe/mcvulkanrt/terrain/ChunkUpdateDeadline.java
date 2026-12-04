package top.ceroxe.mcvulkanrt.terrain;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.jspecify.annotations.Nullable;

/** Lets a deadline wait make progress when a background build runs out of staging space. */
public final class ChunkUpdateDeadline {
    private boolean completed;
    private boolean stagingFull;
    private @Nullable Runnable emptyMeshPublication;

    public void publishEmptyMeshAtDeadline(Runnable publication) {
        emptyMeshPublication = publication;
    }

    public void publishEmptyMesh() {
        var publication = emptyMeshPublication;
        emptyMeshPublication = null;
        if (publication != null) publication.run();
    }

    public synchronized void stagingFull() {
        if (stagingFull) return;
        stagingFull = true;
        notifyAll();
    }

    public synchronized void complete() {
        completed = true;
        notifyAll();
    }

    public void await(Runnable upload) {
        boolean interrupted = false;
        try {
            while (true) {
                synchronized (this) {
                    while (!completed && !stagingFull) {
                        try {
                            wait();
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                    if (completed) break;
                    stagingFull = false;
                }
                // The upload takes the staging lock. A build can signal while holding it.
                upload.run();
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public interface Task {
        @Nullable ChunkUpdateDeadline mcvulkanrt$deadline();
        void mcvulkanrt$deadline(ChunkUpdateDeadline deadline);
    }

    public interface Dispatcher {
        void mcvulkanrt$scheduleDeadlineBuild(RenderSection section, RenderSectionRegion region);
        void mcvulkanrt$finishDeadlineBuilds();
    }
}
