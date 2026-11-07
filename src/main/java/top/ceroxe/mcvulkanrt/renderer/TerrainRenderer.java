package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.lang.ref.WeakReference;
import java.util.Map;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** Persistent terrain instances; synchronous delivery keeps camera and native depth coherent. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static volatile long deliveredFrames;
    private static volatile long tracedFrames, reusedFrames;
    private static volatile int shadowWidth, shadowHeight;
    public static long deliveredFrames() { return deliveredFrames; }
    public static long tracedFrames() { return tracedFrames; }
    public static long reusedFrames() { return reusedFrames; }
    public static int shadowWidth() { return shadowWidth; }
    public static int shadowHeight() { return shadowHeight; }
    private final AtlasReader atlas = new AtlasReader();
    private final ShadowPresenter presenter = new ShadowPresenter();
    private final Long2ObjectLinkedOpenHashMap<ResidentMesh> resident = new Long2ObjectLinkedOpenHashMap<>(1024);
    private final Map<MeshLocation, ResidentMesh> locations = new java.util.HashMap<>();
    private final LongOpenHashSet wanted = new LongOpenHashSet();
    private final SurfaceVisibility surfaces = new SurfaceVisibility();
    private java.util.List<ResourceData> frameData = java.util.List.of();
    private final long offscreenCacheBytes = Math.clamp(Long.getLong("mcvulkanrt.offscreenCacheMiB", 16L), 0L, 128L) * 1024 * 1024;
    private static final long CACHE_GRACE_NS = 3_000_000_000L;
    private Renderer renderer;
    private VulkanFrameInterop interop;
    private long revision, sequence, atlasRevision = -1;
    private long lightRevision = -1;
    private java.util.List<ResourceData> lightData = java.util.List.of();
    private BlockLightIndex.SectionRange receiverLightRange, uploadedLightRange;
    private boolean lightsDisabled;
    private boolean reported;
    private CameraFrame lastCamera;
    private long lastRevision = -1;
    private EnvironmentState lastEnvironment;
    private DistanceFogState lastFog;
    private java.util.List<ResourceData> lastLights;
    private final Duration timeout = Duration.ofMillis(Math.clamp(Long.getLong("mcvulkanrt.timeoutMs", 2000L), 50L, 30_000L));

    public static RendererConfig configuration() {
        return RendererConfig.builder().sceneShaders(ShadowShaders.program()).maxFramesInFlight(2)
                .temporalRendering(TemporalRenderingOptions.disabled()).build();
    }

    @Override public void render(TerrainFrame terrain, CameraFrame camera) {
        presenter.retire();
        if (Boolean.getBoolean("mcvulkanrt.disabled")) { RenderStatus.disabled(); return; }
        if (terrain.sections().isEmpty()) { RenderStatus.waiting("等待地形网格"); return; }
        if (!atlas.poll(terrain)) { RenderStatus.waiting("等待透明纹理"); return; }
        long started = System.nanoTime();
        if (renderer == null) {
            var gpuDevice = presenter.enableGpu();
            renderer = Renderer.open(gpuDevice == null ? configuration() : configuration().copyBuilder()
                    .gpuDevice(gpuDevice).cpuFrameReadbackEnabled(false).build());
            interop = presenter.gpuDelivery() ? renderer.extension(VulkanFrameInterop.class).orElseThrow() : null;
            MCVulkanRTClient.LOG.info("RTRendererAPI 5.0.0 opened: delivery={}, {}",
                    interop == null ? "CPU scoped" : "GPU external image", renderer.health());
        }
        int width = ShadowSampling.extent(camera.width), height = ShadowSampling.extent(camera.height);
        shadowWidth = width; shadowHeight = height;
        presenter.prepareFrame(width, height);
        try (var phase = new RenderPhaseEvent("scene-sync")) { synchronize(terrain, phase); }
        var environment = TerrainBridge.environment();
        var fog = TerrainBridge.fog();
        var lights = lights();
        var dynamic = top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.capture(receiverLightRange).finish(receiverLightRange);
        var surfaceData = surfaces.finish();
        if (frameData.isEmpty() || frameData.get(0) != lights.getFirst() || frameData.get(1) != surfaceData || frameData.get(2) != dynamic) {
            frameData = java.util.List.of(lights.getFirst(), surfaceData, dynamic);
        }
        // Exact inputs only. Native color/depth still render every frame; no stale camera or light approximation.
        if (!Boolean.getBoolean("mcvulkanrt.disableMaskReuse") && camera.sameView(lastCamera)
                && revision == lastRevision && environment.equals(lastEnvironment) && fog.equals(lastFog)
                && frameData == lastLights && presenter.presentCached(width, height)) {
            reusedFrames++; deliveredFrames++;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
            return;
        }
        lastCamera = null;
        var projection = ExactProjectionState.builder(width, height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        long currentSequence = ++sequence;
        var request = RenderFrameRequest.builder(currentSequence, width, height,
                CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                .environment(environment).fog(fog).shaderData(frameData).build();
        try {
            boolean presented = interop == null ? FrameDelivery.present(renderer, request, timeout, presenter::present)
                    : FrameDelivery.presentGpu(renderer, interop, request, timeout, presenter::present, presenter::retire);
            if (!presented) {
                RenderStatus.waiting("等待窗口颜色附件就绪");
                return;
            }
            deliveredFrames++;
            tracedFrames++;
            if ((currentSequence & 63L) == 0) top.ceroxe.mcvulkanrt.RenderGpuTimingEvent.record(renderer, currentSequence);
            lastCamera = camera; lastRevision = revision; lastEnvironment = environment; lastFog = fog; lastLights = frameData;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
            if (!reported) {
                MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, native={}x{}, shadow={}x{}",
                        currentSequence, revision, resident.size(), camera.width, camera.height, width, height);
                reported = true;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("RT frame interrupted", interrupted);
        }
    }

    private void synchronize(TerrainFrame terrain, RenderPhaseEvent phase) {
        var transaction = SceneTransaction.builder(revision + 1);
        boolean changed = false;
        if (atlasRevision != atlas.generation()) {
            transaction.resetScene();
            resident.clear(); locations.clear(); wanted.clear();
            surfaces.reset();
            transaction.upsert(MaterialAsset.builder(1).doubleSided(true)
                    .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED).build());
            changed = true;
        }
        changed |= atlas.publish(transaction);
        wanted.clear();
        surfaces.begin();
        int lightMinX = Integer.MAX_VALUE, lightMinY = lightMinX, lightMinZ = lightMinX;
        int lightMaxX = Integer.MIN_VALUE, lightMaxY = lightMaxX, lightMaxZ = lightMaxX;
        long now = System.nanoTime();
        for (var s : terrain.sections()) {
            if (!wanted.add(s.mesh().id)) continue;
            ResidentMesh retained = resident.getAndMoveToLast(s.mesh().id);
            if (retained == null) {
                var previous = locations.get(new MeshLocation(s.x(), s.y(), s.z(), s.mesh().cutout));
                retained = new ResidentMesh(s, previous, previous == null ? surfaces.allocate() : previous.surfaceKey);
                // A native recompile replaces content, not the section's renderer identity.
                // Stable IDs let the API reuse unchanged geometry/BLAS and upload only dirty attributes.
                transaction.upsert(MeshConverter.convert(s.mesh(), atlas, retained.id));
                phase.meshUploads++;
                if (previous != null) {
                    resident.remove(previous.sourceId);
                    phase.meshReplacements++;
                }
                locations.put(retained.location, retained);
                resident.put(s.mesh().id, retained);
                changed = true;
            }
            retained.lastSeen = now;
            surfaces.select(retained.surfaceKey, s.visibility());
            var bounds = retained.lightRange;
            lightMinX = Math.min(lightMinX, bounds.minX()); lightMinY = Math.min(lightMinY, bounds.minY());
            lightMinZ = Math.min(lightMinZ, bounds.minZ()); lightMaxX = Math.max(lightMaxX, bounds.maxX());
            lightMaxY = Math.max(lightMaxY, bounds.maxY()); lightMaxZ = Math.max(lightMaxZ, bounds.maxZ());
        }
        receiverLightRange = new BlockLightIndex.SectionRange(lightMinX, lightMinY, lightMinZ, lightMaxX, lightMaxY, lightMaxZ);
        long offscreenBytes = 0;
        var expired = resident.long2ObjectEntrySet().fastIterator();
        while (expired.hasNext()) {
            var entry = expired.next();
            ResidentMesh retained = entry.getValue();
            if (wanted.contains(entry.getLongKey())) continue;
            if (retained.source.get() == null || now - retained.lastSeen > CACHE_GRACE_NS) {
                transaction.removeInstance(retained.id).removeMesh(retained.id); expired.remove(); changed = true;
                phase.meshRemovals++;
                surfaces.release(retained.surfaceKey);
                locations.remove(retained.location, retained);
            } else offscreenBytes += retained.estimatedBytes;
        }
        // Access order keeps the least recently seen assets first. Only the cache
        // is evicted: every mesh required by this frame remains resident.
        var oldest = resident.long2ObjectEntrySet().fastIterator();
        while (offscreenBytes > offscreenCacheBytes && oldest.hasNext()) {
            var entry = oldest.next();
            if (wanted.contains(entry.getLongKey())) continue;
            ResidentMesh retained = entry.getValue();
            offscreenBytes -= retained.estimatedBytes;
            locations.remove(retained.location, retained);
            transaction.removeInstance(retained.id).removeMesh(retained.id); oldest.remove(); changed = true;
            phase.meshRemovals++;
            surfaces.release(retained.surfaceKey);
        }
        for (var entries = resident.long2ObjectEntrySet().fastIterator(); entries.hasNext();) {
            var entry = entries.next();
            var retained = entry.getValue();
            if (retained.instance == null) {
                transaction.upsert(retained.instance());
                phase.newInstances++; changed = true;
            }
        }
        if (changed) {
            phase.sceneApplied = true;
            revision = renderer.apply(transaction.build()).acceptedSceneRevision();
            atlasRevision = atlas.generation();
            atlas.accepted();
        }
    }

    private java.util.List<ResourceData> lights() {
        var index = ClientBlockLights.index();
        boolean disabled = Boolean.getBoolean("mcvulkanrt.localLightsDisabled");
        if (lightRevision != index.revision() || lightsDisabled != disabled
                || !java.util.Objects.equals(receiverLightRange, uploadedLightRange)) {
            try (var phase = new RenderPhaseEvent("light-upload-build")) {
                var packed = (disabled ? new BlockLightIndex() : index).pack(receiverLightRange);
                lightData = java.util.List.of(new ResourceData(java.nio.ByteBuffer.wrap(packed.bytes())
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN)));
                lightRevision = index.revision();
                lightsDisabled = disabled;
                uploadedLightRange = receiverLightRange;
                phase.payloadBytes = packed.bytes().length;
                phase.selectedLights = packed.sources(); phase.indexedLights = index.sourceCount();
            }
        }
        return lightData;
    }

    private static final class ResidentMesh {
        final long id, sourceId;
        final int surfaceKey;
        final MeshLocation location;
        final WeakReference<TerrainMesh> source;
        final long estimatedBytes;
        final AffineTransform transform;
        final BlockLightIndex.SectionRange lightRange;
        SceneInstance instance;
        long lastSeen;
        ResidentMesh(TerrainFrame.Section section, ResidentMesh previous, int surfaceKey) {
            TerrainMesh mesh = section.mesh();
            this.surfaceKey = surfaceKey;
            sourceId = mesh.id;
            id = previous == null ? sourceId : previous.id;
            if (previous != null) {
                instance = previous.instance;
            }
            location = new MeshLocation(section.x(), section.y(), section.z(), mesh.cutout);
            transform = new AffineTransform(new float[]{1, 0, 0, location.x, 0, 1, 0, location.y, 0, 0, 1, location.z});
            source = new WeakReference<>(mesh);
            // Match the shader's +/- one-section query around every possible hit position.
            // Actual vertices may extend outside their nominal 16-block section.
            lightRange = new BlockLightIndex.SectionRange(
                    lightSection(location.x, mesh.minX, -1), lightSection(location.y, mesh.minY, -1),
                    lightSection(location.z, mesh.minZ, -1), lightSection(location.x, mesh.maxX, 1),
                    lightSection(location.y, mesh.maxY, 1), lightSection(location.z, mesh.maxZ, 1));
            // Conservative accounting for retained API arrays and GPU geometry;
            // this limits extra offscreen assets, rather than claiming exact VRAM.
            estimatedBytes = mesh.vertexCount * 96L + mesh.indexCount() * 16L;
        }
        SceneInstance instance() {
            if (instance == null) {
                instance = SceneInstance.builder(id, id).transform(transform).visibilityMask(3)
                        .renderState(InstanceRenderState.builder().objectMask(surfaceKey).build()).build();
            }
            return instance;
        }
    }
    private static int lightSection(int origin, float local, int margin) {
        // Non-finite custom geometry conservatively selects the full corresponding axis.
        if (!Float.isFinite(local)) return margin < 0 ? Integer.MIN_VALUE : Integer.MAX_VALUE;
        double section = Math.floor((origin + (double)local + margin * .01) / 16.0) + margin;
        return (int)Math.clamp(section, (double)Integer.MIN_VALUE, (double)Integer.MAX_VALUE);
    }
    private record MeshLocation(int x, int y, int z, boolean cutout) {}

    @Override public void close() {
        presenter.close();
        if (renderer != null) { renderer.close(); renderer = null; }
        interop = null;
        lastCamera = null; lastLights = null; lastEnvironment = null; lastFog = null; lastRevision = -1;
        receiverLightRange = null; uploadedLightRange = null;
        surfaces.reset(); frameData = java.util.List.of();
        atlas.close(); resident.clear(); locations.clear(); wanted.clear(); revision = 0; sequence = 0; atlasRevision = -1; lightRevision = -1; lightData = java.util.List.of(); reported = false;
    }
}
