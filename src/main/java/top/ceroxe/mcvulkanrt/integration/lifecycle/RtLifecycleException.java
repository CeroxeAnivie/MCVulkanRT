package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * Host lifecycle failure carrying a stable machine-readable code.
 */
public final class RtLifecycleException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final RtLifecycleFailureCode failureCode;

    RtLifecycleException(RtLifecycleFailureCode failureCode, String message) {
        super(message);
        this.failureCode = Objects.requireNonNull(failureCode, "failureCode");
    }

    RtLifecycleException(RtLifecycleFailureCode failureCode, String message, Throwable cause) {
        super(message, cause);
        this.failureCode = Objects.requireNonNull(failureCode, "failureCode");
    }

    public RtLifecycleFailureCode failureCode() {
        return failureCode;
    }
}
