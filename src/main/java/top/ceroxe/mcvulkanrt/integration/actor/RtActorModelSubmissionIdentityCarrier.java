package top.ceroxe.mcvulkanrt.integration.actor;

/**
 * Primitive owner identity attached directly to a vanilla model submit.
 *
 * <p>The submit may outlive the renderer callback which created it. Keeping the identity on the
 * submit avoids a per-frame side map and, more importantly, prevents a block-entity model whose
 * animation state is a {@code Float}/{@code Unit} from losing its real G3 owner.</p>
 */
public interface RtActorModelSubmissionIdentityCarrier {
    void mcvulkanrt$setActorModelOwner(RtActorModelOwnerKind kind, long ownerKey);

    RtActorModelOwnerKind mcvulkanrt$actorModelOwnerKind();

    long mcvulkanrt$actorModelOwnerKey();

    void mcvulkanrt$setActorOutlineMetadata(int outlineColor, boolean syntheticOutline);

    int mcvulkanrt$actorOutlineColor();

    boolean mcvulkanrt$isSyntheticActorOutline();
}
