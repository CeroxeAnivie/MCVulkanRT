package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.*;

@Name("mcvulkanrt.MediumWorker") @StackTrace(false)
public final class MediumWorkerCost extends Event implements AutoCloseable {
    public int sections;
    public MediumWorkerCost(int sections) {this.sections=sections;if(RenderCosts.AVAILABLE) begin();}
    @Override public void close() {if(RenderCosts.AVAILABLE) {end();commit();}}
}
