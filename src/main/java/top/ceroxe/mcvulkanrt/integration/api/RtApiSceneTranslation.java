package top.ceroxe.mcvulkanrt.integration.api;

import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;

/** Atomic G4 translation result; a failure never exposes a partial transaction. */
public record RtApiSceneTranslation(
        SceneTransaction transaction,
        RtApiSceneFailureCode failureCode,
        String detail,
        int textureUpserts,
        int materialUpserts,
        int meshUpserts,
        int instanceUpserts,
        long decodedVertexBytes,
        FramePrimitiveBatch primitiveBatch
) {
    public RtApiSceneTranslation {
        if (failureCode == null || detail == null || textureUpserts < 0 || materialUpserts < 0
                || meshUpserts < 0 || instanceUpserts < 0 || decodedVertexBytes < 0L
                || primitiveBatch == null) {
            throw new IllegalArgumentException("translation result metadata is invalid");
        }
        if ((failureCode == RtApiSceneFailureCode.NONE) != (transaction != null)) {
            throw new IllegalArgumentException("translation success and transaction disagree");
        }
    }

    public boolean passed() {
        return failureCode == RtApiSceneFailureCode.NONE;
    }

    static RtApiSceneTranslation blocked(RtApiSceneFailureCode code, String detail) {
        return new RtApiSceneTranslation(null, code, detail, 0, 0, 0, 0, 0L,
                FramePrimitiveBatch.empty());
    }
}
