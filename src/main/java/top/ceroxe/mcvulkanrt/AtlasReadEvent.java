package top.ceroxe.mcvulkanrt;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Threshold;

@Name("mcvulkanrt.AtlasReadback")
@Label("Terrain opacity atlas readback")
@Category("MCVulkanRT")
@Threshold("1 ms")
@StackTrace(false)
public final class AtlasReadEvent extends Event {
    public String operation;
    public int width;
    public int height;
    public AtlasReadEvent(String operation, int width, int height) {
        this.operation = operation;
        this.width = width;
        this.height = height;
    }
}
