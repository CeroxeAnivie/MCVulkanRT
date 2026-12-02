package top.ceroxe.mcvulkanrt.manualprofile;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

@Name("mcvulkanrt.ManualFrame")
@StackTrace(false)
public final class ManualFrameEvent extends Event {
    public long ordinal, cpuStart, cpuEnd;
    public boolean inWorld, paused, focused;
    // Main camera at the frame boundary. Zero means there was no valid pose.
    public long cameraWorld;
    public double cameraX, cameraY, cameraZ;

    // From the previous render return up to this render entry, on the same nanoTime clock.
    public long gapFromOrdinal, tickReturn, pollStart, pollEnd, tickEntry;
    public long packetsStart, packetsEnd, tasksEnd, soundStart, mouseStart, mouseEnd;
    public int clientTicks, imeWrites;
    public long imeWriteNs;
    public int pollCalls, pollCallbacks;
    public int windowCallbacks, mouseCallbacks, keyboardCallbacks;
    public long windowCallbackNs, mouseCallbackNs, keyboardCallbackNs;
    public long pollWallNs, pollCpuNs, callbackNs, longestCallbackNs;
    public String longestCallback;
    public boolean incompleteCallbacks;
    public boolean winGuiSampler;
    public int winGuiSamples, winGuiFailed, winGuiFlags;
}
