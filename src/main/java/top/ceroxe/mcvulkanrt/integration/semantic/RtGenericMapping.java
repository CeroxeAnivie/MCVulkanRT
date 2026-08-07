package top.ceroxe.mcvulkanrt.integration.semantic;

/** Public, generic RTRenderer asset path selected for a Minecraft semantic field. */
public enum RtGenericMapping {
    NONE(false, false, false, false),
    CPU_SECTION_MESH(true, true, false, true),
    MESH_VERTEX_SHADING(true, true, false, true),
    TEXTURE_MATERIAL(true, false, true, false),
    MATERIAL_ONLY(true, false, false, false),
    MESH_INSTANCE(true, true, false, true),
    INSTANCE_MEMBERSHIP(true, false, false, true),
    INSTANCE_TRANSFORM(true, false, false, true),
    INSTANCE_PACKED_LIGHT(true, false, false, false),
    INSTANCE_DIRECTIONAL_LIGHTING(true, false, false, false),
    SCENE_LIGHT(true, false, false, false),
    CPU_DEFORMED_MESH_INSTANCE(true, true, false, true),
    TRANSIENT_MESH_INSTANCE(true, true, false, true),
    FRAME_PRIMITIVE_BATCH(false, false, false, true),
    POST_RT_PRESENTATION(false, false, false, false),
    FRAME_LIGHTMAP(false, false, false, false),
    FRAME_FOG(false, false, false, false),
    FRAME_ENVIRONMENT(false, false, false, false),
    CAMERA_MEDIUM(false, false, false, false);

    private final boolean sceneTransaction;
    private final boolean meshWrite;
    private final boolean textureWrite;
    private final boolean accelerationGeneration;

    RtGenericMapping(
            boolean sceneTransaction,
            boolean meshWrite,
            boolean textureWrite,
            boolean accelerationGeneration
    ) {
        this.sceneTransaction = sceneTransaction;
        this.meshWrite = meshWrite;
        this.textureWrite = textureWrite;
        this.accelerationGeneration = accelerationGeneration;
    }

    boolean sceneTransaction() {
        return sceneTransaction;
    }

    boolean meshWrite() {
        return meshWrite;
    }

    boolean textureWrite() {
        return textureWrite;
    }

    boolean accelerationGeneration() {
        return accelerationGeneration;
    }
}
