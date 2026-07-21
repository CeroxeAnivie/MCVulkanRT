package top.ceroxe.mcvulkanrt.renderer;

/**
 * Minecraft render-hook vocabulary adapter for the generic core timing ledger.
 *
 * <p>Mixin call sites retain their source-engine stage names here. The core
 * ledger deliberately exposes only {@link FrameStageTiming}; mapping the enum
 * at this boundary prevents host lifecycle terminology from becoming a core
 * API requirement.</p>
 */
public final class LevelRendererStageTiming {
    public enum Stage {
        OBS_LEVEL_START, OBS_SKY, OBS_ENVIRONMENT, OBS_FRAME_STATE, OBS_VISIBLE_SECTIONS,
        REPOSITION, SUBMIT_FEATURES, SUBMIT_ENTITIES, SUBMIT_BLOCK_ENTITIES,
        SUBMIT_DESTROY_ANIMATION, SUBMIT_PARTICLES, SUBMIT_OUTLINE_GIZMOS,
        POST_SUBMIT_RT, DYNAMIC_COLLECTION_END, PREPARE_RT_TERRAIN, TRY_RT_REPLACEMENT,
        PREPARE_FEATURES, FRAME_GRAPH_ALLOC, CHUNK_RENDER_PREPARE, FRAME_GRAPH_PASS_SETUP,
        FRAME_GRAPH_EXECUTE, FRAME_GRAPH_CLEANUP, COMPILE_SECTIONS, TERRAIN_UPLOAD,
        OCCLUSION, TAIL
    }

    private LevelRendererStageTiming() {
    }

    public static void beginFrame(long hostFrameSequence) {
        FrameStageTiming.beginFrame(hostFrameSequence);
    }

    public static void transition(Stage nextStage) {
        FrameStageTiming.transition(FrameStageTiming.Stage.valueOf(nextStage.name()));
    }

    public static void endFrame() {
        FrameStageTiming.endFrame();
    }

    public static String completedFrameAsLogFragment(long hostFrameSequence) {
        return FrameStageTiming.completedFrameAsLogFragment(hostFrameSequence);
    }
}
