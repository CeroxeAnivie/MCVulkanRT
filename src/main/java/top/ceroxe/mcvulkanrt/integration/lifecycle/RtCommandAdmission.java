package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * Immediate O(1) result of attempting to enter the bounded submission lane.
 */
public final class RtCommandAdmission<T> {
    private static final RtCommandAdmission<?>[] REJECTED = rejectedAdmissions();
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
        RtLifecycleFailureCode checked = Objects.requireNonNull(failureCode, "failureCode");
        if (checked == RtLifecycleFailureCode.NONE) {
            throw new IllegalArgumentException("NONE cannot reject a command");
        }
        @SuppressWarnings("unchecked")
        RtCommandAdmission<T> cached = (RtCommandAdmission<T>) REJECTED[checked.ordinal()];
        return cached;
    }

    private static RtCommandAdmission<?>[] rejectedAdmissions() {
        RtLifecycleFailureCode[] values = RtLifecycleFailureCode.values();
        RtCommandAdmission<?>[] admissions = new RtCommandAdmission<?>[values.length];
        for (RtLifecycleFailureCode value : values) {
            if (value != RtLifecycleFailureCode.NONE) {
                admissions[value.ordinal()] = new RtCommandAdmission<>(null, value);
            }
        }
        return admissions;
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
