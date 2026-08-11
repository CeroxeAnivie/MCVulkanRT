package top.ceroxe.mcvulkanrt.integration.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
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
    private static final RtVertexLayout LAYOUT = new RtVertexLayout(20, 0, 12, -1, -1, -1);

    private RtRendererApiSceneRuntimeSelfTest() {
    }

    public static void main(String[] arguments) {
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
        providerWorldResetIsAtomic(persistent, dynamic, texture);
        System.out.println("G4_API_RUNTIME_CONTENT_GATE_PASS cameraOnlySkipped=true resourceChangeQueued=true");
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
        ByteBuffer vertices = ByteBuffer.allocateDirect(20 * 3).order(ByteOrder.nativeOrder());
        vertex(vertices, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
        vertex(vertices, 1.0F, 0.0F, 0.0F, 1.0F, 0.0F);
        vertex(vertices, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F);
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

    private static void vertex(ByteBuffer target, float x, float y, float z, float u, float v) {
        target.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v);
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
