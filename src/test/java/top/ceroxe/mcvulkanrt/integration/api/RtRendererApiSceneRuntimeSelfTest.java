package top.ceroxe.mcvulkanrt.integration.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneCompileResult;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicInstance;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicMaterial;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRegistry;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneFrame;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicTexture;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneCompiler;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;

/** G4 content-generation gate: camera publications are skipped, real resource changes are not. */
public final class RtRendererApiSceneRuntimeSelfTest {
    private static final long MESH_ID = 0x101L;
    private static final long MATERIAL_ID = 0x202L;
    private static final long TEXTURE_ID = 0x303L;
    private static final RtVertexLayout LAYOUT = new RtVertexLayout(24, 0, 12, 20, -1, -1);

    private RtRendererApiSceneRuntimeSelfTest() {
    }

    public static void main(String[] arguments) {
        check(RtRendererApiSceneRuntime.acceptsExtractionBoundary(
                        RtClientRuntimeProfile.CAPTURE_ONLY),
                "G4 capture-only profile lost its extraction submission boundary");
        check(RtRendererApiSceneRuntime.acceptsExtractionBoundary(
                        RtClientRuntimeProfile.G5_PROVIDER_ONLY),
                "G5 Provider profile lost its extraction submission boundary");
        check(!RtRendererApiSceneRuntime.acceptsExtractionBoundary(
                        RtClientRuntimeProfile.G6_WORLD_COMPOSITION),
                "G6 admitted a scene before prepared geometry completed");
        RtRenderIr first = frame(1L, 7L, 1L, 0.0F, 0);
        RtPersistentSceneCompiler persistentCompiler = new RtPersistentSceneCompiler();
        RtPersistentSceneSnapshot persistent = compile(persistentCompiler, first);
        RtDynamicSceneRegistry dynamicRegistry = new RtDynamicSceneRegistry();
        var dynamic = dynamic(dynamicRegistry, first, 1L);
        RtResolvedTexture texture = texture(1L);

        RtRenderIr cameraOnly = frame(2L, 7L, 1L, 4.0F, 0);
        RtPersistentSceneSnapshot cameraPersistent = compile(persistentCompiler, cameraOnly);
        check(RtRendererApiSceneRuntime.sameTranslatableContent(
                        persistent, dynamic, texture, cameraPersistent, dynamic, texture),
                "camera-only publication manufactured an API translation");

        RtRenderIr geometryChanged = frame(3L, 8L, 2L, 4.0F, 1);
        RtPersistentSceneSnapshot changedPersistent = compile(persistentCompiler, geometryChanged);
        var changedDynamic = dynamic(dynamicRegistry, geometryChanged, 2L);
        check(!RtRendererApiSceneRuntime.sameTranslatableContent(
                        cameraPersistent, dynamic, texture, changedPersistent, changedDynamic, texture),
                "real geometry generation was incorrectly skipped");

        RtResolvedTexture reloaded = texture(2L);
        check(!RtRendererApiSceneRuntime.sameTranslatableContent(
                        changedPersistent, changedDynamic, texture,
                        changedPersistent, changedDynamic, reloaded),
                "atlas generation was incorrectly skipped");
        translatedVertexColorRetainsRgbaAbi(persistent, dynamic, texture);
        providerWorldResetIsAtomic(persistent, dynamic, texture);
        preparedPublicationIdentityIsNotSkipped(persistent, dynamic, texture);
        providerSceneFramePacingIsCausal();
        System.out.println("G4_API_RUNTIME_CONTENT_GATE_PASS cameraOnlySkipped=true "
                + "resourceChangeQueued=true g6SceneFramePacing=true");
    }

    private static void providerSceneFramePacingIsCausal() {
        check(!RtProviderSceneFramePacer.blocksNextScene(false, true, 4L, 0L, -1L),
                "G5 was incorrectly coupled to the G6 composition frame barrier");
        check(!RtProviderSceneFramePacer.blocksNextScene(true, false, -1L, 0L, -1L),
                "G6 blocked before any Provider scene was accepted");
        check(RtProviderSceneFramePacer.blocksNextScene(true, false, 0L, 0L, 0L),
                "revision zero advanced before its first completed RT frame");
        check(RtProviderSceneFramePacer.blocksNextScene(true, false, 7L, 1L, 6L),
                "a newer accepted scene advanced before that revision was rendered");
        check(RtProviderSceneFramePacer.blocksNextScene(true, true, 7L, 2L, 7L),
                "scene translation overlapped in-flight RT frame work");
        check(!RtProviderSceneFramePacer.blocksNextScene(true, false, 7L, 2L, 7L),
                "completed accepted scene did not release the next translation");
    }

    private static void preparedPublicationIdentityIsNotSkipped(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        RtPreparedSceneSnapshot first = new RtPreparedSceneSnapshot(
                1L, 11L, 3L, 5L,
                new top.ceroxe.rt.renderer.api.TextureAsset[0],
                new top.ceroxe.rt.renderer.api.MaterialAsset[0],
                new top.ceroxe.rt.renderer.api.MeshAsset[0],
                new top.ceroxe.rt.renderer.api.SceneInstance[0]
        );
        RtPreparedSceneSnapshot second = new RtPreparedSceneSnapshot(
                2L, 12L, 3L, 5L,
                new top.ceroxe.rt.renderer.api.TextureAsset[0],
                new top.ceroxe.rt.renderer.api.MaterialAsset[0],
                new top.ceroxe.rt.renderer.api.MeshAsset[0],
                new top.ceroxe.rt.renderer.api.SceneInstance[0]
        );
        check(RtRendererApiSceneRuntime.sameTranslatableContent(
                        persistent, dynamic, texture, first,
                        persistent, dynamic, texture, first),
                "the same immutable prepared publication was not coalesced");
        check(!RtRendererApiSceneRuntime.sameTranslatableContent(
                        persistent, dynamic, texture, first,
                        persistent, dynamic, texture, second),
                "a new prepared publication was incorrectly skipped");
    }

    private static void translatedVertexColorRetainsRgbaAbi(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        RtApiSceneTranslation translation = new RtRendererApiSceneTranslator()
                .translate(persistent, dynamic, texture);
        check(translation.passed(), "color sentinel translation was blocked: " + translation);
        var mesh = translation.transaction().upserts().meshes().getFirst();
        // Non-symmetric channels ensure a RRGGBBAA/ABGR mix-up cannot hide behind gray or alpha.
        check(mesh.vertexColorsRgba8().get(0) == 0x7f_30_20_10,
                "translator corrupted the packed RGBA8 vertex-color ABI");
    }

    private static void providerWorldResetIsAtomic(
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture
    ) {
        RtRendererApiSceneTranslator translator = new RtRendererApiSceneTranslator();
        RtApiSceneTranslation first = translator.translate(persistent, dynamic, texture);
        check(first.passed(), "initial Provider transaction was blocked: " + first);
        check(first.transaction().revision() == 0L && !first.transaction().reset(),
                "initial Provider transaction used the wrong epoch contract");

        translator.reset();
        RtApiSceneTranslation reset = translator.translate(persistent, dynamic, texture);
        check(reset.passed(), "world-reset Provider transaction was blocked: " + reset);
        check(reset.transaction().revision() == 1L,
                "world reset regressed the monotonic Provider revision");
        check(reset.transaction().reset(),
                "world reset did not atomically clear the previous Provider scene");

        RtApiSceneTranslation next = translator.translate(persistent, dynamic, texture);
        check(next.passed() && next.transaction().revision() == 2L,
                "post-reset Provider revision did not continue monotonically");
        check(!next.transaction().reset(),
                "world-reset obligation leaked into a later transaction");
    }

    private static RtPersistentSceneSnapshot compile(
            RtPersistentSceneCompiler compiler, RtRenderIr frame) {
        var result = compiler.compile(frame);
        check(result.passed(), "persistent fixture rejected: " + result);
        return result.snapshot();
    }

    private static RtDynamicSceneSnapshot dynamic(
            RtDynamicSceneRegistry registry, RtRenderIr frame, long revision) {
        RtDynamicSceneCompileResult result = registry.apply(new RtDynamicSceneFrame(
                revision, revision, frame.sceneRevision(), revision, frame.frameSequence(),
                List.of(new RtDynamicInstance(
                        MESH_ID, revision, MESH_ID, frame.sections().get(0).geometryRevision(),
                        MATERIAL_ID, 1L, 0, RtRasterSemantic.OPAQUE,
                        RtRenderIrTransform.identity(), true)),
                List.of(new RtDynamicMaterial(MATERIAL_ID, 1L, TEXTURE_ID, 0, 0.0F, 0xffff_ffff)),
                List.of(new RtDynamicTexture(
                        TEXTURE_ID, revision,
                        (0x1234L ^ TEXTURE_ID) * 0x1000_0000_01B3L))));
        check(result.passed(), "dynamic fixture rejected: " + result);
        return result.snapshot();
    }

    private static RtRenderIr frame(
            long frameSequence, long sceneRevision, long geometryRevision, float cameraX, int index) {
        ByteBuffer vertices = ByteBuffer.allocateDirect(24 * 3).order(ByteOrder.nativeOrder());
        vertex(vertices, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0x10, 0x20, 0x30, 0x7f);
        vertex(vertices, 1.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0x40, 0x50, 0x60, 0xff);
        vertex(vertices, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F, 0x70, 0x80, 0x90, 0xff);
        vertices.flip();
        ByteBuffer indices = ByteBuffer.allocateDirect(Short.BYTES * 3).order(ByteOrder.nativeOrder());
        indices.putShort((short) index).putShort((short) 1).putShort((short) 2).flip();
        RtRenderIrSection section = new RtRenderIrSection(
                MESH_ID, geometryRevision, 0, 1L, LAYOUT.stride(), 3, Short.BYTES, 3,
                vertices, indices, LAYOUT,
                new RtMaterialBinding(MATERIAL_ID, TEXTURE_ID, 0, 0.0F),
                RtRasterSemantic.OPAQUE, RtRenderIrTransform.identity());
        return new RtRenderIr(frameSequence, sceneRevision,
                new RtRenderIrCamera(new float[]{
                        1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1
                }, cameraX, 64.0D, 0.0D), List.of(section));
    }

    private static void vertex(
            ByteBuffer target, float x, float y, float z, float u, float v,
            int red, int green, int blue, int alpha
    ) {
        target.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v)
                .put((byte) red).put((byte) green).put((byte) blue).put((byte) alpha);
    }

    private static RtResolvedTexture texture(long revision) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(4)
                .put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
        pixels.flip();
        return RtResolvedTexture.of(TEXTURE_ID, revision, 1, 1, 1, 0x1234L, pixels.asReadOnlyBuffer());
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
