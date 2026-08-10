package top.ceroxe.mcvulkanrt.integration.scene;

/** Result of one atomic G3 dynamic scene admission. */
public record RtDynamicSceneCompileResult(
        boolean passed,
        RtDynamicSceneFailureCode failureCode,
        String detail,
        RtDynamicSceneSnapshot snapshot
) {
    static RtDynamicSceneCompileResult pass(RtDynamicSceneSnapshot snapshot, String detail) {
        return new RtDynamicSceneCompileResult(true, RtDynamicSceneFailureCode.NONE, detail, snapshot);
    }

    static RtDynamicSceneCompileResult blocked(
            RtDynamicSceneFailureCode code, String detail, RtDynamicSceneSnapshot snapshot
    ) {
        return new RtDynamicSceneCompileResult(false, code, detail, snapshot);
    }
}
