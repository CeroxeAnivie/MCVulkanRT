package top.ceroxe.mcvulkanrt.integration.actor;

/** Synchronous handoff; implementations must finish reading before {@link #publish} returns. */
@FunctionalInterface
public interface RtActorFrameSink {
    boolean publish(RtActorPublishedFrame frame);
}
