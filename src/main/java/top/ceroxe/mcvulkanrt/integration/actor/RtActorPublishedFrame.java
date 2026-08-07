package top.ceroxe.mcvulkanrt.integration.actor;

/**
 * Allocation-free synchronous view of one completed actor-model frame.
 *
 * <p>The view is valid only during {@link RtActorFrameSink#publish}. This explicit borrow prevents
 * a scene consumer from retaining mutable page banks across the next Minecraft frame.</p>
 */
public final class RtActorPublishedFrame {
    private RtActorModelAssetCatalog assets;
    private RtActorMaterialCatalog materials;
    private RtActorModelFramePayload payload;
    private long frameSequence;
    private long resourceGeneration;
    private long environmentRevision;
    private long environmentLevelEpoch;
    private double cameraX;
    private double cameraY;
    private double cameraZ;
    private RtActorDirectionalLightingProfile directionalLightingProfile;
    private boolean open;

    void open(
            long frameSequence,
            long resourceGeneration,
            long environmentRevision,
            long environmentLevelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ,
            RtActorDirectionalLightingProfile directionalLightingProfile,
            RtActorModelAssetCatalog assets,
            RtActorMaterialCatalog materials,
            RtActorModelFramePayload payload
    ) {
        if (open || frameSequence <= 0L || resourceGeneration <= 0L
                || environmentRevision <= 0L || environmentLevelEpoch <= 0L
                || !Double.isFinite(cameraX) || !Double.isFinite(cameraY)
                || !Double.isFinite(cameraZ) || directionalLightingProfile == null) {
            throw new IllegalStateException("actor published-frame borrow is invalid");
        }
        this.frameSequence = frameSequence;
        this.resourceGeneration = resourceGeneration;
        this.environmentRevision = environmentRevision;
        this.environmentLevelEpoch = environmentLevelEpoch;
        this.cameraX = cameraX;
        this.cameraY = cameraY;
        this.cameraZ = cameraZ;
        this.directionalLightingProfile = directionalLightingProfile;
        this.assets = assets;
        this.materials = materials;
        this.payload = payload;
        open = true;
    }

    void closeBorrow() {
        open = false;
        assets = null;
        materials = null;
        payload = null;
        frameSequence = 0L;
        resourceGeneration = 0L;
        environmentRevision = 0L;
        environmentLevelEpoch = 0L;
        cameraX = 0.0;
        cameraY = 0.0;
        cameraZ = 0.0;
        directionalLightingProfile = null;
    }

    public long frameSequence() { requireOpen(); return frameSequence; }
    public long resourceGeneration() { requireOpen(); return resourceGeneration; }
    public long environmentRevision() { requireOpen(); return environmentRevision; }
    public long environmentLevelEpoch() { requireOpen(); return environmentLevelEpoch; }
    public double cameraX() { requireOpen(); return cameraX; }
    public double cameraY() { requireOpen(); return cameraY; }
    public double cameraZ() { requireOpen(); return cameraZ; }
    public RtActorDirectionalLightingProfile directionalLightingProfile() {
        requireOpen(); return directionalLightingProfile;
    }
    public int submissionCount() { requireOpen(); return payload.submissionCount(); }
    public int partCount() { requireOpen(); return payload.partCount(); }
    public RtActorModelOwnerKind ownerKind(int submission) {
        requireOpen(); return payload.ownerKind(submission);
    }
    public long ownerKey(int submission) { requireOpen(); return payload.ownerKey(submission); }
    public long ownerGeneration(int submission) {
        requireOpen(); return payload.ownerGeneration(submission);
    }
    public int modelId(int submission) { requireOpen(); return payload.modelId(submission); }
    public int renderTypeId(int submission) {
        requireOpen(); return payload.renderTypeId(submission);
    }
    public int spriteId(int submission) { requireOpen(); return payload.spriteId(submission); }
    public int occurrence(int submission) { requireOpen(); return payload.occurrence(submission); }
    public int packedLight(int submission) { requireOpen(); return payload.packedLight(submission); }
    public int overlay(int submission) { requireOpen(); return payload.overlay(submission); }
    public int tint(int submission) { requireOpen(); return payload.tint(submission); }
    public int outlineColor(int submission) {
        requireOpen(); return payload.outlineColor(submission);
    }
    public int flags(int submission) { requireOpen(); return payload.flags(submission); }
    public int firstPart(int submission) { requireOpen(); return payload.firstPart(submission); }
    public int submissionPartCount(int submission) {
        requireOpen(); return payload.submissionPartCount(submission);
    }
    public boolean hasDecal(int submission) { requireOpen(); return payload.hasDecal(submission); }
    public boolean hasTextureTransform(int submission) {
        requireOpen(); return payload.hasTextureTransform(submission);
    }
    public float textureTransformElement(int submission, int element) {
        requireOpen(); return payload.textureTransformElement(submission, element);
    }
    public float decalElement(int submission, int element) {
        requireOpen(); return payload.decalElement(submission, element);
    }
    public float rootTransformElement(int submission, int element) {
        requireOpen(); return payload.rootTransformElement(submission, element);
    }
    public int partSubmission(int part) { requireOpen(); return payload.partSubmission(part); }
    public int partAssetId(int part) { requireOpen(); return payload.partAssetId(part); }
    public float partTransformElement(int part, int element) {
        requireOpen(); return payload.partTransformElement(part, element);
    }
    public RtActorModelAssetDefinition asset(int assetId) {
        requireOpen(); return assets.asset(resourceGeneration, assetId);
    }
    public RtActorRenderTypeDefinition renderType(int renderTypeId) {
        requireOpen(); return materials.renderType(resourceGeneration, renderTypeId);
    }
    public RtActorSpriteDefinition sprite(int spriteId) {
        requireOpen();
        return spriteId < 0 ? null : materials.sprite(resourceGeneration, spriteId);
    }

    private void requireOpen() {
        if (!open) throw new IllegalStateException("actor published-frame borrow has expired");
    }
}
