package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * Bounded cold-path failure detail. Hot-path aggregation uses only the stable code.
 */
public record RtLifecycleFailureDetail(
        RtLifecycleFailureCode code,
        String exceptionType,
        String boundedMessage
) {
    private static final RtLifecycleFailureDetail NONE =
            new RtLifecycleFailureDetail(RtLifecycleFailureCode.NONE, "", "");
    private static final int MAX_MESSAGE_LENGTH = 256;

    public RtLifecycleFailureDetail {
        code = Objects.requireNonNull(code, "code");
        exceptionType = Objects.requireNonNull(exceptionType, "exceptionType");
        boundedMessage = Objects.requireNonNull(boundedMessage, "boundedMessage");
    }

    static RtLifecycleFailureDetail none() {
        return NONE;
    }

    static RtLifecycleFailureDetail from(RtLifecycleFailureCode code, Throwable failure) {
        String message = failure == null || failure.getMessage() == null ? "" : failure.getMessage();
        if (message.length() > MAX_MESSAGE_LENGTH) {
            message = message.substring(0, MAX_MESSAGE_LENGTH);
        }
        return new RtLifecycleFailureDetail(
                code,
                failure == null ? "" : failure.getClass().getName(),
                message
        );
    }

    public boolean isNone() {
        return code == RtLifecycleFailureCode.NONE;
    }
}
