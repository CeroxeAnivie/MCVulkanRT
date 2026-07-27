package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtCommandAdmission;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtCompletion;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtRendererLifecycle;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;

import java.util.Objects;

/** Narrow public-API-only boundary from the client-thread G8 owner to the G1 submission lane. */
public interface RtSceneApplyGateway {
    ApplyTicket apply(SceneTransaction transaction);

    RtLifecycleSnapshot lifecycleSnapshot();

    static RtSceneApplyGateway lifecycle(RtRendererLifecycle lifecycle) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        return new RtSceneApplyGateway() {
            @Override
            public ApplyTicket apply(SceneTransaction transaction) {
                RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admission =
                        lifecycle.apply(transaction);
                return admission.accepted()
                        ? ApplyTicket.accepted(admission.completion())
                        : ApplyTicket.rejected(admission.failureCode());
            }

            @Override
            public RtLifecycleSnapshot lifecycleSnapshot() {
                return lifecycle.snapshot();
            }
        };
    }

    /** Poll-only completion surface; implementations must never run caller code on Provider lane. */
    interface ApplyTicket {
        static ApplyTicket accepted(
                RtCompletion<RayTracingRenderer.SceneUpdateResult> completion
        ) {
            RtCompletion<RayTracingRenderer.SceneUpdateResult> checked =
                    Objects.requireNonNull(completion, "completion");
            return new ApplyTicket() {
                @Override
                public boolean accepted() {
                    return true;
                }

                @Override
                public RtLifecycleFailureCode rejection() {
                    return RtLifecycleFailureCode.NONE;
                }

                @Override
                public boolean isDone() {
                    return checked.isDone();
                }

                @Override
                public RayTracingRenderer.SceneUpdateResult resultNow() {
                    return checked.resultNow().orElse(null);
                }

                @Override
                public Throwable failureNow() {
                    return checked.failureNow().orElse(null);
                }

                @Override
                public RtLifecycleFailureCode completionFailureCode() {
                    Throwable failure = checked.failureNow().orElse(null);
                    return failure instanceof top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleException lifecycle
                            ? lifecycle.failureCode() : RtLifecycleFailureCode.COMMAND_FAILED;
                }

                @Override
                public boolean commandTimingAvailable() {
                    return checked.commandTimingAvailable();
                }

                @Override
                public long commandQueueNanos() {
                    return checked.commandQueueNanosNow();
                }

                @Override
                public long commandExecutionNanos() {
                    return checked.commandExecutionNanosNow();
                }

                @Override
                public long commandCompletedNanos() {
                    return checked.commandCompletedNanosNow();
                }
            };
        }

        static ApplyTicket rejected(RtLifecycleFailureCode rejection) {
            RtLifecycleFailureCode checked = Objects.requireNonNull(rejection, "rejection");
            if (checked == RtLifecycleFailureCode.NONE) {
                throw new IllegalArgumentException("rejected apply requires a failure code");
            }
            return new ApplyTicket() {
                @Override
                public boolean accepted() {
                    return false;
                }

                @Override
                public RtLifecycleFailureCode rejection() {
                    return checked;
                }

                @Override
                public boolean isDone() {
                    return false;
                }

                @Override
                public RayTracingRenderer.SceneUpdateResult resultNow() {
                    return null;
                }

                @Override
                public Throwable failureNow() {
                    return null;
                }

                @Override
                public RtLifecycleFailureCode completionFailureCode() {
                    return checked;
                }
            };
        }

        boolean accepted();

        RtLifecycleFailureCode rejection();

        boolean isDone();

        RayTracingRenderer.SceneUpdateResult resultNow();

        Throwable failureNow();

        RtLifecycleFailureCode completionFailureCode();

        default boolean commandTimingAvailable() {
            return false;
        }

        default long commandQueueNanos() {
            return 0L;
        }

        default long commandExecutionNanos() {
            return 0L;
        }

        default long commandCompletedNanos() {
            return 0L;
        }
    }
}
