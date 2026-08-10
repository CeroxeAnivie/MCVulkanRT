package top.ceroxe.mcvulkanrt.integration.scene;

/** Result of one atomic Render IR to persistent-scene compilation attempt. */
public record RtSceneCompileResult(
        Status status,
        RtSceneFailureCode failureCode,
        String detail,
        RtPersistentSceneSnapshot snapshot
) {
    static RtSceneCompileResult pass(RtPersistentSceneSnapshot snapshot, String detail) {
        return new RtSceneCompileResult(Status.PASS, RtSceneFailureCode.NONE, detail, snapshot);
    }

    static RtSceneCompileResult blocked(
            RtSceneFailureCode failureCode,
            String detail,
            RtPersistentSceneSnapshot snapshot
    ) {
        return new RtSceneCompileResult(Status.BLOCKED, failureCode, detail, snapshot);
    }

    public boolean passed() {
        return status == Status.PASS;
    }

    public enum Status { PASS, BLOCKED }
}
