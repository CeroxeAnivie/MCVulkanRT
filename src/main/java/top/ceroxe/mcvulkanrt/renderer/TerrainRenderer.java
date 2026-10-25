package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;

/** Retained BLAS plus frame-local instances; synchronous delivery keeps camera and depth coherent. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static volatile long deliveredFrames;
    public static long deliveredFrames() { return deliveredFrames; }
    private final AtlasReader atlas = new AtlasReader();
    private final Set<Long> resident = new HashSet<>();
    private Renderer renderer;
    private long revision, sequence, atlasRevision = -1;
    private boolean reported;
    private final Duration timeout = Duration.ofMillis(Math.clamp(Long.getLong("mcvulkanrt.timeoutMs", 2000L), 50L, 30_000L));

    public static RendererConfig configuration() {
        return RendererConfig.expertBuilder().temporalRendering(TemporalRenderingOptions.disabled()).build();
    }

    @Override public void render(TerrainFrame terrain, CameraFrame camera) {
        if (Boolean.getBoolean("mcvulkanrt.disabled")) { RenderStatus.disabled(); return; }
        if (terrain.sections().isEmpty()) { RenderStatus.waiting("等待地形网格"); return; }
        AtlasReader.Image image = atlas.poll();
        if (image == null) { RenderStatus.waiting("等待图集"); return; }
        long started = System.nanoTime();
        if (renderer == null) {
            renderer = RendererBootstrap.open(configuration());
            MCVulkanRTClient.LOG.info("RTRendererAPI 4.2.2 opened: {}", renderer.health());
        }
        synchronize(terrain, image);
        var instances = new ArrayList<PrimitiveInstance>(terrain.sections().size());
        for (var s : terrain.sections()) {
            instances.add(PrimitiveInstance.builder(s.mesh().id)
                    .transform(new AffineTransform(new float[]{1, 0, 0, s.x(), 0, 1, 0, s.y(), 0, 0, 1, s.z()}))
                    .surfaceVisibility(s.visibility()).build());
        }
        var projection = ExactProjectionState.builder(camera.width, camera.height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        long currentSequence = ++sequence;
        var request = RenderFrameRequest.builder(currentSequence, camera.width, camera.height,
                CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                .environment(TerrainBridge.environment()).fog(TerrainBridge.fog())
                .primitiveBatch(FramePrimitiveBatch.of(instances)).build();
        try {
            CpuFrame frame = FrameDelivery.render(renderer, request, timeout);
            if (!CpuPresenter.present(frame.pixelsRgba8(), camera.width, camera.height)) {
                throw new IllegalStateException("Unsupported or resized main color attachment");
            }
            deliveredFrames++;
            RenderStatus.active(instances.size(), (System.nanoTime() - started) / 1_000_000.0);
            if (!reported) {
                MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, extent={}x{}",
                        currentSequence, frame.renderedSceneRevision(), instances.size(), camera.width, camera.height);
                reported = true;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("RT frame interrupted", interrupted);
        }
    }

    private void synchronize(TerrainFrame terrain, AtlasReader.Image image) {
        var transaction = SceneTransaction.builder(revision + 1);
        boolean changed = false;
        if (atlasRevision != image.revision()) {
            var texture = TextureAsset.builder(1, image.width(), image.height())
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).pixelsRgba8(image.rgba()).build();
            transaction.upsert(texture);
            if (atlasRevision < 0) {
                transaction.upsert(MaterialAsset.builder(1).baseColorTextureId(1).roughness(.9f).doubleSided(true).build());
                transaction.upsert(MaterialAsset.builder(2).baseColorTextureId(1).roughness(.9f).doubleSided(true)
                        .blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).build());
            }
            changed = true;
        }
        Set<Long> wanted = new HashSet<>();
        for (var s : terrain.sections()) {
            if (wanted.add(s.mesh().id) && !resident.contains(s.mesh().id)) {
                transaction.upsert(MeshConverter.convert(s.mesh())); changed = true;
            }
        }
        for (long id : resident) if (!wanted.contains(id)) { transaction.removeMesh(id); changed = true; }
        if (changed) {
            revision = renderer.apply(transaction.build()).acceptedSceneRevision();
            resident.clear(); resident.addAll(wanted); atlasRevision = image.revision();
        }
    }

    @Override public void close() {
        if (renderer != null) { renderer.close(); renderer = null; }
        atlas.close(); resident.clear(); revision = 0; sequence = 0; atlasRevision = -1; reported = false;
    }
}
