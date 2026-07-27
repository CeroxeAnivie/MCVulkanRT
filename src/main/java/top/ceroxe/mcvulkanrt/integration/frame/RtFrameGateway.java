package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtCommandAdmission;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtCompletion;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleException;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.util.Objects;

/** Public-API-only G9 boundary to the renderer single-writer lane. */
public interface RtFrameGateway {
    Ticket<RayTracingRenderer.FrameSubmissionAttempt> submit(RenderFrameRequest request);

    Ticket<VulkanFrameInterop.FramePollResult> pollCompleted();

    static RtFrameGateway lifecycle(RtRendererLifecycle lifecycle) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        return new RtFrameGateway() {
            @Override
            public Ticket<RayTracingRenderer.FrameSubmissionAttempt> submit(RenderFrameRequest request) {
                return ticket(lifecycle.trySubmit(request));
            }

            @Override
            public Ticket<VulkanFrameInterop.FramePollResult> pollCompleted() {
                return ticket(lifecycle.pollLatestGpuFrame());
            }
        };
    }

    private static <T> Ticket<T> ticket(RtCommandAdmission<T> admission) {
        if (!admission.accepted()) return Ticket.rejected(admission.failureCode());
        return Ticket.accepted(admission.completion());
    }

    interface Ticket<T> {
        static <T> Ticket<T> accepted(RtCompletion<T> completion) {
            RtCompletion<T> checked = Objects.requireNonNull(completion, "completion");
            return new Ticket<>() {
                @Override public boolean accepted() { return true; }
                @Override public RtLifecycleFailureCode rejection() { return RtLifecycleFailureCode.NONE; }
                @Override public boolean isDone() { return checked.isDone(); }
                @Override public T resultNow() { return checked.resultNow().orElse(null); }
                @Override public Throwable failureNow() { return checked.failureNow().orElse(null); }
                @Override public RtLifecycleFailureCode completionFailureCode() {
                    Throwable failure = checked.failureNow().orElse(null);
                    return failure instanceof RtLifecycleException lifecycleFailure
                            ? lifecycleFailure.failureCode() : RtLifecycleFailureCode.COMMAND_FAILED;
                }
            };
        }

        static <T> Ticket<T> rejected(RtLifecycleFailureCode code) {
            RtLifecycleFailureCode checked = Objects.requireNonNull(code, "code");
            if (checked == RtLifecycleFailureCode.NONE) {
                throw new IllegalArgumentException("rejected frame ticket requires a failure code");
            }
            return new Ticket<>() {
                @Override public boolean accepted() { return false; }
                @Override public RtLifecycleFailureCode rejection() { return checked; }
                @Override public boolean isDone() { return false; }
                @Override public T resultNow() { return null; }
                @Override public Throwable failureNow() { return null; }
                @Override public RtLifecycleFailureCode completionFailureCode() { return checked; }
            };
        }

        boolean accepted();
        RtLifecycleFailureCode rejection();
        boolean isDone();
        T resultNow();
        Throwable failureNow();
        RtLifecycleFailureCode completionFailureCode();
    }
}
