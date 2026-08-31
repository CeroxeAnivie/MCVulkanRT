package top.ceroxe.mcvulkanrt.semantic;

/**
 * Platform-neutral facts emitted by the G1 terminal relay.
 *
 * <p>The enum deliberately describes an API fact rather than a Minecraft
 * object or a future RT operation.  A backend can therefore replay the same
 * package without knowing how the original call was produced.</p>
 */
public enum SemanticEventType {
    BUFFER_CREATE,
    TEXTURE_CREATE,
    TEXTURE_VIEW_CREATE,
    SAMPLER_CREATE,
    QUERY_POOL_CREATE,
    TRANSIENT_SLICE,
    TRANSIENT_UPLOAD,
    RESOURCE_CLOSE,
    MAPPED_WRITE,
    RENDER_PASS_BEGIN,
    RENDER_PASS_END,
    SHADER_PREPARE,
    PIPELINE_PREPARE,
    PIPELINE_CACHE_CLEAR,
    PIPELINE_BIND,
    TEXTURE_BIND,
    UNIFORM_BIND,
    VERTEX_BIND,
    INDEX_BIND,
    SCISSOR,
    VIEWPORT,
    CLEAR_COLOR,
    CLEAR_COLOR_DEPTH,
    CLEAR_DEPTH,
    BUFFER_WRITE,
    BUFFER_COPY,
    TEXTURE_WRITE,
    TEXTURE_WRITE_NATIVE_IMAGE,
    BUFFER_TO_TEXTURE_COPY,
    TEXTURE_TO_BUFFER_COPY,
    TEXTURE_COPY,
    RESOURCE_GENERATION,
    ATTACHMENT_CHECKPOINT,
    DYNAMIC_UNIFORM,
    DIRECT_DRAW,
    MULTI_DRAW,
    INDIRECT_DRAW,
    PRESENT,
    TIMESTAMP,
    FENCE_CREATE,
    FENCE_AWAIT,
    VIEW_MATRIX,
    ENVIRONMENT,
    SOURCE_WITNESS,
    WORLD_BEGIN,
    WORLD_END,
    SUBMIT,
    /** A physical terminal submit retained inside an open world interval. */
    SUBMIT_BOUNDARY,
    REJECTION,
    /** Explicit witness that a LOAD attachment refers to prior established content. */
    RESOURCE_CONTENT_WITNESS
}
