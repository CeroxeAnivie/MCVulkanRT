package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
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
    private final CpuPresenter presenter = new CpuPresenter();
    private final Map<Long, ResidentMesh> resident = new LinkedHashMap<>(1024, .75f, true);
    private final Map<MeshLocation, ResidentMesh> locations = new java.util.HashMap<>();
    private final Set<Long> wanted = new HashSet<>();
    private final long offscreenCacheBytes = Math.clamp(Long.getLong("mcvulkanrt.offscreenCacheMiB", 16L), 0L, 128L) * 1024 * 1024;
    private static final long CACHE_GRACE_NS = 3_000_000_000L;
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
        if (!atlas.poll(terrain)) { RenderStatus.waiting("等待透明纹理"); return; }
        long started = System.nanoTime();
        if (renderer == null) {
            renderer = RendererBootstrap.open(configuration());
            ShadowShaders.requireInstalled();
            MCVulkanRTClient.LOG.info("RTRendererAPI 4.2.2 opened: {}", renderer.health());
        }
        synchronize(terrain);
        var instances = new ArrayList<PrimitiveInstance>(resident.size());
        for (var entry : resident.entrySet()) {
            var retained = entry.getValue();
            instances.add(retained.instance(wanted.contains(entry.getKey()) ? 3 : 2));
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
            if (!FrameDelivery.present(renderer, request, timeout, presenter::present)) {
                RenderStatus.waiting("等待窗口颜色附件就绪");
                return;
            }
            deliveredFrames++;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
            if (!reported) {
                MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, extent={}x{}",
                        currentSequence, revision, instances.size(), camera.width, camera.height);
                reported = true;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("RT frame interrupted", interrupted);
        }
    }

    private void synchronize(TerrainFrame terrain) {
        var transaction = SceneTransaction.builder(revision + 1);
        boolean changed = false;
        if (atlasRevision != atlas.generation()) {
            transaction.resetScene();
            resident.clear(); locations.clear(); wanted.clear();
            transaction.upsert(MaterialAsset.builder(1).doubleSided(true)
                    .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED).build());
            changed = true;
        }
        changed |= atlas.publish(transaction);
        wanted.clear();
        long now = System.nanoTime();
        for (var s : terrain.sections()) {
            if (!wanted.add(s.mesh().id)) continue;
            ResidentMesh retained = resident.get(s.mesh().id);
            if (retained == null) {
                transaction.upsert(MeshConverter.convert(s.mesh(), atlas));
                retained = new ResidentMesh(s);
                var replaced = locations.put(retained.location, retained);
                if (replaced != null) {
                    resident.remove(replaced.id);
                    transaction.removeMesh(replaced.id);
                }
                resident.put(s.mesh().id, retained);
                changed = true;
            }
            retained.lastSeen = now;
            retained.visibility = s.visibility();
        }
        long offscreenBytes = 0;
        var expired = resident.entrySet().iterator();
        while (expired.hasNext()) {
            var entry = expired.next();
            ResidentMesh retained = entry.getValue();
            if (wanted.contains(entry.getKey())) continue;
            if (retained.source.get() == null || now - retained.lastSeen > CACHE_GRACE_NS) {
                transaction.removeMesh(entry.getKey()); expired.remove(); changed = true;
                locations.remove(retained.location, retained);
            } else offscreenBytes += retained.estimatedBytes;
        }
        // Access order keeps the least recently seen assets first. Only the cache
        // is evicted: every mesh required by this frame remains resident.
        var oldest = resident.entrySet().iterator();
        while (offscreenBytes > offscreenCacheBytes && oldest.hasNext()) {
            var entry = oldest.next();
            if (wanted.contains(entry.getKey())) continue;
            ResidentMesh retained = entry.getValue();
            offscreenBytes -= retained.estimatedBytes;
            locations.remove(retained.location, retained);
            transaction.removeMesh(entry.getKey()); oldest.remove(); changed = true;
        }
        if (changed) {
            revision = renderer.apply(transaction.build()).acceptedSceneRevision();
            atlasRevision = atlas.generation();
            atlas.accepted();
        }
    }

    private static final class ResidentMesh {
        final long id;
        final MeshLocation location;
        final WeakReference<TerrainMesh> source;
        final long estimatedBytes;
        final AffineTransform transform;
        PrimitiveInstance instance;
        int instanceMask;
        float instanceVisibility;
        float visibility;
        long lastSeen;
        ResidentMesh(TerrainFrame.Section section) {
            TerrainMesh mesh = section.mesh();
            id = mesh.id;
            location = new MeshLocation(section.x(), section.y(), section.z(), mesh.cutout);
            transform = new AffineTransform(new float[]{1, 0, 0, location.x, 0, 1, 0, location.y, 0, 0, 1, location.z});
            source = new WeakReference<>(mesh);
            // Conservative accounting for retained API arrays and GPU geometry;
            // this limits extra offscreen assets, rather than claiming exact VRAM.
            estimatedBytes = mesh.vertexCount * 96L + mesh.indexCount() * 16L;
        }
        PrimitiveInstance instance(int mask) {
            if (instance == null || instanceMask != mask || Float.compare(instanceVisibility, visibility) != 0) {
                instance = PrimitiveInstance.builder(id).transform(transform).visibilityMask(mask)
                        .surfaceVisibility(visibility).build();
                instanceMask = mask; instanceVisibility = visibility;
            }
            return instance;
        }
    }
    private record MeshLocation(int x, int y, int z, boolean cutout) {}

    @Override public void close() {
        if (renderer != null) { renderer.close(); renderer = null; }
        presenter.close(); atlas.close(); resident.clear(); locations.clear(); wanted.clear(); revision = 0; sequence = 0; atlasRevision = -1; reported = false;
    }
}
