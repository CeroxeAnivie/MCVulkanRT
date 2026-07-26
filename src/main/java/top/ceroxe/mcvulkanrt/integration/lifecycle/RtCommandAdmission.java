package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * Immediate O(1) result of attempting to enter the bounded submission lane.
 */
public final class RtCommandAdmission<T> {
    private final RtCompletion<T> completion;
    private final RtLifecycleFailureCode failureCode;

    private RtCommandAdmission(RtCompletion<T> completion, RtLifecycleFailureCode failureCode) {
        this.completion = completion;
        this.failureCode = failureCode;
    }

    static <T> RtCommandAdmission<T> accepted(RtCompletion<T> completion) {
        return new RtCommandAdmission<>(
                Objects.requireNonNull(completion, "completion"),
                RtLifecycleFailureCode.NONE
        );
    }

    static <T> RtCommandAdmission<T> rejected(RtLifecycleFailureCode failureCode) {
        return new RtCommandAdmission<>(null, Objects.requireNonNull(failureCode, "failureCode"));
    }

    public boolean accepted() {
        return completion != null;
    }

    public RtLifecycleFailureCode failureCode() {
        return failureCode;
    }

    public RtCompletion<T> completion() {
        if (completion == null) {
            throw new IllegalStateException("rejected admission has no completion");
        }
        return completion;
    }
}
