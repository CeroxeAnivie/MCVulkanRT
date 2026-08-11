package top.ceroxe.mcvulkanrt.integration.scene;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import top.ceroxe.mcvulkanrt.integration.api.RtApiSceneFailureCode;
import top.ceroxe.mcvulkanrt.integration.api.RtApiSceneTranslation;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneTranslator;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** End-to-end G4 host proof for API ordering, cache ownership, and fail-closed publication. */
public final class RtRendererApiSceneTranslatorSelfTest {
    private static final long MESH_ID = 0x101L;
    private static final long MATERIAL_ID = 0x202L;
    private static final long TEXTURE_ID = 0x303L;
    private static final RtVertexLayout LAYOUT = new RtVertexLayout(20, 0, 12, -1, -1, -1);
    private static final RtMaterialBinding MATERIAL =
            new RtMaterialBinding(MATERIAL_ID, TEXTURE_ID, 0, 0.0F);

    private RtRendererApiSceneTranslatorSelfTest() {
    }

    public static void main(String[] args) {
        RtRenderIr source = frame(1L, 7L, 1L, 0.0F, 0, 1, 2);
        RtPersistentSceneCompiler persistentCompiler = new RtPersistentSceneCompiler();
        RtSceneCompileResult persistentResult = persistentCompiler.compile(source);
        check(persistentResult.passed(), "persistent compiler rejected translator fixture: " + persistentResult);

        RtDynamicSceneRegistry dynamicRegistry = new RtDynamicSceneRegistry();
        RtDynamicSceneFrame dynamicFrame = RtDynamicSceneAdapter.adapt(
                source, 1L, 1L, 1L, 0x1234L);
        RtDynamicSceneCompileResult dynamicResult = dynamicRegistry.apply(dynamicFrame);
        check(dynamicResult.passed(), "dynamic registry rejected translator fixture: " + dynamicResult);

        RtResolvedTexture texture = texture(1L);
        dynamicAssetsShareOneAtomicTransaction(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        coalescedPreparedSnapshotIsSelfContained(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        RtRendererApiSceneTranslator translator = new RtRendererApiSceneTranslator();
        RtApiSceneTranslation first = translator.translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        check(first.passed(), "complete G4 translation was blocked: " + first);
        check(first.transaction().upserts().textures().size() == 1
                        && first.transaction().upserts().materials().size() == 1
                        && first.transaction().upserts().meshes().size() == 1
                        && first.transaction().upserts().instances().size() == 1,
                "transaction did not publish dependencies in the public API closure: " + first.transaction());
        check(first.transaction().upserts().textures().get(0).id() == TEXTURE_ID
                        && first.transaction().upserts().materials().get(0).id() == MATERIAL_ID
                        && first.transaction().upserts().meshes().get(0).id() == MESH_ID,
                "transaction dependency identities diverged from the source scene");

        RtRenderIr negativeIdentitySource = frameWithMeshId(-MESH_ID, 4L, 7L, 1L, 0.0F,
                0, 1, 2);
        RtSceneCompileResult negativePersistent = new RtPersistentSceneCompiler().compile(
                negativeIdentitySource);
        RtDynamicSceneCompileResult negativeDynamic = new RtDynamicSceneRegistry().apply(
                RtDynamicSceneAdapter.adapt(negativeIdentitySource, 1L, 1L, 1L, 0x1234L));
        RtApiSceneTranslation negativeIdentity = new RtRendererApiSceneTranslator().translate(
                negativePersistent.snapshot(), negativeDynamic.snapshot(), texture);
        check(negativeIdentity.passed()
                        && negativeIdentity.transaction().upserts().meshes().get(0).id() >= 0L
                        && negativeIdentity.transaction().upserts().instances().get(0).id() >= 0L
                        && negativeIdentity.transaction().upserts().instances().get(0).meshAssetId()
                        == negativeIdentity.transaction().upserts().meshes().get(0).id(),
                "signed Minecraft identities were not losslessly mapped to the non-negative API namespace: "
                        + negativeIdentity);

        RtApiSceneTranslation repeated = translator.translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        check(repeated.passed() && repeated.textureUpserts() == 0 && repeated.materialUpserts() == 0
                        && repeated.meshUpserts() == 0 && repeated.instanceUpserts() == 0
                        && repeated.decodedVertexBytes() == 0L,
                "unchanged generation was decoded or uploaded again: " + repeated);

        RtRenderIr cameraOnlySource = frame(2L, 7L, 1L, 3.0F, 0, 1, 2);
        RtSceneCompileResult cameraOnlyPersistent = persistentCompiler.compile(cameraOnlySource);
        check(cameraOnlyPersistent.passed()
                        && cameraOnlyPersistent.snapshot().sceneRevision()
                        != persistentResult.snapshot().sceneRevision()
                        && cameraOnlyPersistent.snapshot().sourceSceneRevision() == 7L,
                "camera-only source revision fixture was not published correctly");
        RtDynamicSceneCompileResult cameraOnlyDynamic = dynamicRegistry.apply(
                RtDynamicSceneAdapter.adapt(cameraOnlySource, 2L, 2L, 1L, 0x1234L));
        check(cameraOnlyDynamic.passed(), "camera-only dynamic frame was rejected: " + cameraOnlyDynamic);
        RtApiSceneTranslation cameraOnly = translator.translate(
                cameraOnlyPersistent.snapshot(), cameraOnlyDynamic.snapshot(), texture);
        check(cameraOnly.passed() && cameraOnly.transaction().revision()
                        == cameraOnlyPersistent.snapshot().sceneRevision(),
                "camera-only frame was blocked by mismatched revision semantics: " + cameraOnly);

        RtDynamicSceneCompileResult atlasReloadDynamic = dynamicRegistry.apply(
                RtDynamicSceneAdapter.adapt(cameraOnlySource, 3L, 3L, 2L, 0x5678L));
        RtResolvedTexture reloadedTexture = texture(2L, 0x5678L);
        RtApiSceneTranslation atlasReload = translator.translate(
                cameraOnlyPersistent.snapshot(), atlasReloadDynamic.snapshot(), reloadedTexture);
        check(atlasReload.passed()
                        && atlasReload.transaction().revision() > cameraOnly.transaction().revision()
                        && atlasReload.textureUpserts() == 1 && atlasReload.materialUpserts() == 0
                        && atlasReload.meshUpserts() == 0 && atlasReload.instanceUpserts() == 0,
                "atlas reload did not receive a monotonic API transaction: " + atlasReload);

        RtApiSceneTranslation wrongTextureContent = new RtRendererApiSceneTranslator().translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture(1L, 0x5678L));
        check(wrongTextureContent.failureCode() == RtApiSceneFailureCode.TEXTURE_CONTENT_CONFLICT,
                "same-revision atlas content mismatch escaped the G4 boundary: " + wrongTextureContent);

        RtDynamicSceneSnapshot mismatchedTopology = new RtDynamicSceneSnapshot(
                dynamicResult.snapshot().frameSequence(), dynamicResult.snapshot().dynamicSceneRevision(),
                dynamicResult.snapshot().topologyRevision() + 1L,
                dynamicResult.snapshot().materialRevision(), dynamicResult.snapshot().instances(),
                dynamicResult.snapshot().materials(), dynamicResult.snapshot().textures(),
                dynamicResult.snapshot().fingerprint());
        RtApiSceneTranslation revisionBlocked = new RtRendererApiSceneTranslator().translate(
                persistentResult.snapshot(), mismatchedTopology, texture);
        check(revisionBlocked.failureCode() == RtApiSceneFailureCode.SNAPSHOT_REVISION_CONFLICT,
                "source revision mismatch did not fail closed: " + revisionBlocked);

        RtDynamicSceneSnapshot missingMesh = new RtDynamicSceneSnapshot(
                dynamicResult.snapshot().frameSequence(), dynamicResult.snapshot().dynamicSceneRevision(),
                dynamicResult.snapshot().topologyRevision(), dynamicResult.snapshot().materialRevision(),
                MapSupport.instanceWithMissingMesh(dynamicResult.snapshot().instances()),
                dynamicResult.snapshot().materials(), dynamicResult.snapshot().textures(),
                dynamicResult.snapshot().fingerprint());
        RtRendererApiSceneTranslator failureIsolation = new RtRendererApiSceneTranslator();
        RtApiSceneTranslation missing = failureIsolation.translate(
                persistentResult.snapshot(), missingMesh, texture);
        check(missing.failureCode() == RtApiSceneFailureCode.MISSING_DEPENDENCY,
                "missing mesh dependency was not rejected: " + missing);
        RtApiSceneTranslation recovered = failureIsolation.translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        check(recovered.passed() && recovered.textureUpserts() == 1 && recovered.materialUpserts() == 1
                        && recovered.meshUpserts() == 1 && recovered.instanceUpserts() == 1,
                "failed translation polluted the cache: " + recovered);

        RtRenderIr invalidIndexSource = frame(3L, 8L, 1L, 0.0F, 1, 2, 99);
        RtSceneCompileResult invalidPersistent = new RtPersistentSceneCompiler().compile(invalidIndexSource);
        RtDynamicSceneCompileResult invalidDynamic = new RtDynamicSceneRegistry().apply(
                RtDynamicSceneAdapter.adapt(invalidIndexSource, 1L, 1L, 1L, 0x1234L));
        RtApiSceneTranslation invalidMesh = new RtRendererApiSceneTranslator().translate(
                invalidPersistent.snapshot(), invalidDynamic.snapshot(), texture);
        check(invalidMesh.failureCode() == RtApiSceneFailureCode.INVALID_MESH
                        || invalidMesh.failureCode() == RtApiSceneFailureCode.API_CONTRACT_REJECTION,
                "invalid index escaped the API boundary: " + invalidMesh);

        translator.reset();
        RtApiSceneTranslation afterReset = translator.translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        check(afterReset.passed()
                        && afterReset.transaction().revision() > atlasReload.transaction().revision()
                        && afterReset.transaction().reset()
                        && afterReset.textureUpserts() == 1 && afterReset.materialUpserts() == 1
                        && afterReset.meshUpserts() == 1 && afterReset.instanceUpserts() == 1,
                "world reset retained API cache state or regressed the Provider revision: "
                        + afterReset);
        RtApiSceneTranslation afterResetNext = translator.translate(
                persistentResult.snapshot(), dynamicResult.snapshot(), texture);
        check(afterResetNext.passed()
                        && afterResetNext.transaction().revision() > afterReset.transaction().revision()
                        && !afterResetNext.transaction().reset()
                        && afterResetNext.textureUpserts() == 0 && afterResetNext.materialUpserts() == 0
                        && afterResetNext.meshUpserts() == 0 && afterResetNext.instanceUpserts() == 0,
                "world reset obligation was not consumed atomically: " + afterResetNext);

        System.out.printf(
                "G4_API_TRANSLATOR_PASS revision=%d upserts=%d/%d/%d/%d cameraOnlyRevision=%d%n",
                first.transaction().revision(), first.textureUpserts(), first.materialUpserts(),
                first.meshUpserts(), first.instanceUpserts(), cameraOnly.transaction().revision());
    }

    private static void dynamicAssetsShareOneAtomicTransaction(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        RtRendererApiSceneTranslator translator = new RtRendererApiSceneTranslator();
        RtPreparedSceneSnapshot prepared = preparedSnapshot(1L, 11L, 3L, 5L, 10_000L);
        RtApiSceneTranslation combined = translator.translate(
                persistent, dynamic, texture, prepared);
        check(combined.passed(), "combined G6 transaction was blocked: " + combined);
        check(combined.transaction().upserts().textures().size() == 2
                        && combined.transaction().upserts().materials().size() == 2
                        && combined.transaction().upserts().meshes().size() == 2
                        && combined.transaction().upserts().instances().size() == 2,
                "terrain/prepared assets did not share one transaction: "
                        + combined.transaction());

        RtPreparedSceneSnapshot removal = emptyPreparedSnapshot(2L, 12L, 3L, 5L);
        RtApiSceneTranslation removals = translator.translate(
                persistent, dynamic, texture, removal);
        check(removals.passed()
                        && removals.detail().contains("prepared-only")
                        && removals.transaction().removals().meshIds().remaining() == 1
                        && removals.transaction().removals().instanceIds().remaining() == 1
                        && removals.transaction().removals().materialIds().remaining() == 1
                        && removals.transaction().removals().textureIds().remaining() == 1,
                "prepared retirements escaped the combined transaction: " + removals);

        RtApiSceneTranslation duplicateOwnerIds = new RtRendererApiSceneTranslator().translate(
                persistent, dynamic, texture,
                duplicatePreparedIds(3L, 21L, 4L, 6L, 30_000L));
        check(duplicateOwnerIds.failureCode() == RtApiSceneFailureCode.API_CONTRACT_REJECTION,
                "duplicate prepared IDs escaped the transaction ledger: " + duplicateOwnerIds);

        RtRendererApiSceneTranslator terrainOwner = new RtRendererApiSceneTranslator();
        check(terrainOwner.translate(persistent, dynamic, texture).passed(),
                "terrain ownership seed failed");
        RtApiSceneTranslation emptyPrepared = terrainOwner.translate(
                persistent, dynamic, texture, emptyPreparedSnapshot(4L, 31L, 5L, 7L));
        check(emptyPrepared.passed()
                        && emptyPrepared.transaction().removals().meshIds().remaining() == 0
                        && emptyPrepared.transaction().removals().instanceIds().remaining() == 0,
                "an empty prepared closure retired terrain-owned assets: " + emptyPrepared);

        DynamicAssets collidingMaterial = dynamicAssets(40_000L, MATERIAL_ID);
        RtApiSceneTranslation materialCollision = terrainOwner.translate(
                persistent, dynamic, texture,
                new RtPreparedSceneSnapshot(
                        5L, 41L, 6L, 8L,
                        new TextureAsset[]{collidingMaterial.texture()},
                        new MaterialAsset[]{collidingMaterial.material()},
                        new MeshAsset[]{collidingMaterial.mesh()},
                        new SceneInstance[]{collidingMaterial.instance()}
                ));
        check(materialCollision.failureCode() == RtApiSceneFailureCode.API_CONTRACT_REJECTION,
                "prepared material could overwrite a terrain-owned material: " + materialCollision);
    }

    private static void coalescedPreparedSnapshotIsSelfContained(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        DynamicAssets predecessor = dynamicAssets(50_000L, 50_002L);
        DynamicAssets latest = dynamicAssets(60_000L, 60_002L);
        RtPreparedSceneSnapshot coalescedLatest = new RtPreparedSceneSnapshot(
                2L, 52L, 9L, 11L,
                new TextureAsset[]{predecessor.texture(), latest.texture()},
                new MaterialAsset[]{predecessor.material(), latest.material()},
                new MeshAsset[]{predecessor.mesh(), latest.mesh()},
                new SceneInstance[]{predecessor.instance(), latest.instance()}
        );
        RtApiSceneTranslation result = new RtRendererApiSceneTranslator().translate(
                persistent, dynamic, texture, coalescedLatest);
        check(result.passed()
                        && result.textureUpserts() == 3
                        && result.materialUpserts() == 3
                        && result.meshUpserts() == 3
                        && result.instanceUpserts() == 3,
                "latest-only handoff lost a predecessor dependency: " + result);
    }

    private static RtPreparedSceneSnapshot preparedSnapshot(
            long sceneRevision, long frame, long epoch, long generation, long baseId
    ) {
        DynamicAssets assets = dynamicAssets(baseId, baseId + 2L);
        return new RtPreparedSceneSnapshot(
                sceneRevision, frame, epoch, generation,
                new TextureAsset[]{assets.texture()}, new MaterialAsset[]{assets.material()},
                new MeshAsset[]{assets.mesh()}, new SceneInstance[]{assets.instance()}
        );
    }

    private static RtPreparedSceneSnapshot duplicatePreparedIds(
            long sceneRevision, long frame, long epoch, long generation, long baseId
    ) {
        DynamicAssets assets = dynamicAssets(baseId, baseId + 2L);
        return new RtPreparedSceneSnapshot(
                sceneRevision, frame, epoch, generation,
                new TextureAsset[]{assets.texture(), assets.texture()},
                new MaterialAsset[]{assets.material()}, new MeshAsset[]{assets.mesh()},
                new SceneInstance[]{assets.instance()}
        );
    }

    private static RtPreparedSceneSnapshot emptyPreparedSnapshot(
            long sceneRevision, long frame, long epoch, long generation
    ) {
        return new RtPreparedSceneSnapshot(
                sceneRevision, frame, epoch, generation,
                new TextureAsset[0], new MaterialAsset[0], new MeshAsset[0],
                new SceneInstance[0]
        );
    }

    private static DynamicAssets dynamicAssets(long baseId, long materialId) {
        TextureAsset texture = TextureAsset.color(
                baseId + 1L, 1, 1, new byte[]{-1, -1, -1, -1});
        MaterialAsset material = MaterialAsset.builder(materialId)
                .baseColorTexture(texture)
                .build();
        MeshAsset mesh = MeshAsset.triangles(
                baseId + 3L,
                new float[]{0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F},
                new int[]{0, 1, 2}, material.id());
        SceneInstance instance = SceneInstance.builder(baseId + 4L, mesh.id()).build();
        return new DynamicAssets(texture, material, mesh, instance);
    }

    private record DynamicAssets(
            TextureAsset texture,
            MaterialAsset material,
            MeshAsset mesh,
            SceneInstance instance
    ) {
    }

    private static RtRenderIr frame(
            long frameSequence, long sourceSceneRevision, long geometryRevision, float cameraX,
            int firstIndex, int secondIndex, int thirdIndex
    ) {
        return frameWithMeshId(MESH_ID, frameSequence, sourceSceneRevision, geometryRevision,
                cameraX, firstIndex, secondIndex, thirdIndex);
    }

    private static RtRenderIr frameWithMeshId(
            long meshId, long frameSequence, long sourceSceneRevision, long geometryRevision,
            float cameraX, int firstIndex, int secondIndex, int thirdIndex
    ) {
        ByteBuffer vertices = ByteBuffer.allocateDirect(20 * 3).order(ByteOrder.nativeOrder());
        putVertex(vertices, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
        putVertex(vertices, 1.0F, 0.0F, 0.0F, 1.0F, 0.0F);
        putVertex(vertices, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F);
        vertices.flip();
        ByteBuffer indices = ByteBuffer.allocateDirect(Short.BYTES * 3).order(ByteOrder.nativeOrder());
        indices.putShort((short) firstIndex).putShort((short) secondIndex).putShort((short) thirdIndex);
        indices.flip();
        RtRenderIrSection section = new RtRenderIrSection(
                meshId, geometryRevision, 0, 1L, LAYOUT.stride(), 3, Short.BYTES, 3,
                vertices, indices, LAYOUT, MATERIAL,
                RtRasterSemantic.OPAQUE, RtRenderIrTransform.identity());
        return new RtRenderIr(frameSequence, sourceSceneRevision,
                new RtRenderIrCamera(new float[]{
                        1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1
                }, cameraX, 64.0D, 0.0D), List.of(section));
    }

    private static void putVertex(ByteBuffer target, float x, float y, float z, float u, float v) {
        target.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v);
    }

    private static RtResolvedTexture texture(long revision) {
        return texture(revision, 0x1234L);
    }

    private static RtResolvedTexture texture(long revision, long fingerprint) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(4).put((byte) 255).put((byte) 255)
                .put((byte) 255).put((byte) 255);
        pixels.flip();
        return RtResolvedTexture.of(
                TEXTURE_ID, revision, 1, 1, 1, fingerprint, pixels.asReadOnlyBuffer());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class MapSupport {
        private MapSupport() {
        }

        static java.util.Map<Long, RtDynamicInstance> instanceWithMissingMesh(
                java.util.Map<Long, RtDynamicInstance> source
        ) {
            RtDynamicInstance original = source.values().iterator().next();
            RtDynamicInstance missing = new RtDynamicInstance(
                    original.instanceId(), original.instanceRevision(), 0xDEADL,
                    original.meshRevision(), original.materialId(), original.materialRevision(),
                    original.layerId(), original.rasterSemantic(), original.transform(), original.visible());
            return java.util.Map.of(missing.instanceId(), missing);
        }
    }
}
