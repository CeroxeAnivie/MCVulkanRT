package top.ceroxe.mcvulkanrt.integration.actor;

import top.ceroxe.rt.renderer.api.DirectionalDiffuseState;

/**
 * Immutable frame-owned translation of Minecraft's cardinal-lighting dimension profile.
 *
 * <p>The API state is prebuilt once per profile and face policy. Actor frames therefore publish
 * a reference to a stable semantic value instead of allocating a builder per submission. The
 * profile changes instance shading only; geometry and acceleration-structure ownership remain
 * unchanged across a dimension transition.</p>
 */
public enum RtActorDirectionalLightingProfile {
    DEFAULT(
            state(false, false), state(true, false)
    ),
    NETHER(
            state(false, true), state(true, true)
    );

    private final DirectionalDiffuseState authoredFaces;
    private final DirectionalDiffuseState flipOnBackFace;

    RtActorDirectionalLightingProfile(
            DirectionalDiffuseState authoredFaces,
            DirectionalDiffuseState flipOnBackFace
    ) {
        this.authoredFaces = authoredFaces;
        this.flipOnBackFace = flipOnBackFace;
    }

    public DirectionalDiffuseState state(boolean perFaceLighting) {
        return perFaceLighting ? flipOnBackFace : authoredFaces;
    }

    private static DirectionalDiffuseState state(boolean perFaceLighting, boolean nether) {
        float secondY = nether ? -1.0F : 1.0F;
        return DirectionalDiffuseState.builder()
                .coordinateSpace(DirectionalDiffuseState.CoordinateSpace.WORLD)
                .firstDirection(0.2F, 1.0F, -0.7F)
                .firstIntensity(0.6F)
                .secondDirection(-0.2F, secondY, 0.7F)
                .secondIntensity(0.6F)
                .ambient(0.4F)
                .backFacePolicy(perFaceLighting
                        ? DirectionalDiffuseState.BackFacePolicy.FLIP_ON_BACK_FACE
                        : DirectionalDiffuseState.BackFacePolicy.KEEP_AUTHORED)
                .build();
    }
}
