package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Debug-only readback of the bridge probe's texel and its Minecraft destination. */
final class DielectricProbe {
    private static final String ENV = "RTR_DIELECTRIC_PROBE";
    private static final int MAX_READBACKS_PER_POSE = 4;
    private static final String STAGE_OUTPUT = System.getProperty("mcvulkanrt.dielectricStageOutput");
    private static final Set<String> STAGE_PHASES = stagePhases();
    private static final Motion MOTION = Motion.fromEnvironment();
    private static final Config CONFIG = Config.fromEnvironment();
    static final boolean ENABLED = MOTION != null || CONFIG != null;
    static final boolean TRACKS_MOTION = MOTION != null;
    private static String motionPhase;
    private static long lastMotionCamera = Long.MIN_VALUE;
    private static int motionFrames;
    private static int poseFrames;
    private static double[] motionTarget;
    private static boolean recorded;
    private static Completion completion;

    private static Set<String> stagePhases() {
        String phases = System.getProperty("mcvulkanrt.dielectricStagePhases", "sweep-14");
        return Arrays.stream(phases.split(","))
                .map(String::trim)
                .filter(phase -> !phase.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    record Completion(long sequence, boolean readbackOk, Float coverage, float[] finalRgba, float[] trackedRgba) {}

    private record Motion(double x, double y, double z, long firstSequence, int count) {
        static Motion fromEnvironment() {
            String value = System.getenv("RTR_DIELECTRIC_PROBE_MOTION");
            if (value == null || value.isBlank()) return null;
            try {
                String[] fields = value.split(",", -1);
                if (fields.length != 5) throw new IllegalArgumentException();
                double x = Double.parseDouble(fields[0]), y = Double.parseDouble(fields[1]), z = Double.parseDouble(fields[2]);
                long start = Long.parseUnsignedLong(fields[3]);
                int count = Integer.parseInt(fields[4]);
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || count < 1 || count > 64)
                    throw new IllegalArgumentException();
                return new Motion(x, y, z, start, count);
            } catch (IllegalArgumentException invalid) {
                MCVulkanRTClient.LOG.warn("Ignoring RTR_DIELECTRIC_PROBE_MOTION: expected x,y,z,firstSequence,count (1..64 native frames)");
                return null;
            }
        }

        Config project(CameraFrame camera) {
            return project(camera, x, y, z);
        }

        Config project(CameraFrame camera, double x, double y, double z) {
            var view = matrix(camera.cameraToWorld()).invert().transform(new Vector4d(x, y, z, 1));
            var clip = matrix(camera.projection()).transform(view);
            double u = .5 + .5 * clip.x / clip.w, v = .5 - .5 * clip.y / clip.w;
            return clip.w > 0 && u >= 0 && u < 1 && v >= 0 && v < 1 ? new Config(u, v, firstSequence) : null;
        }

        private static Matrix4d matrix(double[] rows) {
            return new Matrix4d().set(rows).transpose();
        }
    }

    private record Config(double u, double v, long firstSequence) {
        static Config fromEnvironment() {
            String value = System.getProperty("mcvulkanrt.dielectricProbe");
            if(value==null||value.isBlank())value=System.getenv(ENV);
            if (value == null || value.isBlank()) return null;
            try {
                String[] fields = value.split(",", -1);
                if (fields.length != 3 || !isDecimal(fields[0]) || !isDecimal(fields[1]) || !fields[2].matches("[0-9]+"))
                    throw new IllegalArgumentException();
                double u = Double.parseDouble(fields[0]), v = Double.parseDouble(fields[1]);
                long firstSequence = Long.parseUnsignedLong(fields[2]);
                if (!(u >= 0 && u < 1 && v >= 0 && v < 1)) throw new IllegalArgumentException();
                return new Config(u, v, firstSequence);
            } catch (IllegalArgumentException invalid) {
                MCVulkanRTClient.LOG.warn("Ignoring dielectric probe: expected top-left u,v in [0,1) and a nonnegative first frame sequence");
                return null;
            }
        }

        private static boolean isDecimal(String field) {
            return field.matches("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
        }
    }

    private record Pixel(int x, int y) {
        static Pixel fromUv(Config uv, int width, int height) {
            return new Pixel(Math.min(width - 1, (int) (uv.u * width)), Math.min(height - 1, (int) (uv.v * height)));
        }

        @Override public String toString() { return x + "," + y; }
    }

    private final long sequence;
    private final CameraFrame camera;
    private final String phase;
    private final Pixel signalPixel, nativePixel;
    private final Config trackedUv;
    private final int nativeGlY;
    private final Path stageOutput;
    private boolean resolvedPass;
    private final boolean hasRefinement;

        private boolean readbackOk = true;
    private Float coverage;
    private float[] finalRgba;
    private float[] trackedRgba;

    static DielectricProbe start(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal, GpuTextureView refinement) {
        if (MOTION != null) return motion(sequence, sceneRevision, camera, signal, refinement);
        if (CONFIG == null || recorded || Long.compareUnsigned(sequence, CONFIG.firstSequence) < 0) return null;
        if (WorldFrameCapture.WATER && !WorldFrameCapture.requested()) return null;
        recorded = true;
        return new DielectricProbe(sequence, sceneRevision, camera, signal, refinement, CONFIG, "parked");
    }

    static void motionPhase(String phase) {
        motionPhase = phase;
        poseFrames = 0;
    }
    static void motionTarget(double x, double y, double z) { motionTarget = new double[]{x, y, z}; }
    static void clearMotionTarget() { motionTarget = null; }
    static int motionFrames() { return motionFrames; }

    static DielectricProbe missingSignal(CameraFrame camera) {
        return MOTION == null ? null : motion(0, 0, camera, null, null);
    }

    private static DielectricProbe motion(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal, GpuTextureView refinement) {
        if (motionPhase == null || camera == null || lastMotionCamera == camera.sequence || poseFrames >= MAX_READBACKS_PER_POSE)
            return null;
        var uv = motionTarget == null ? MOTION.project(camera)
                : MOTION.project(camera, motionTarget[0], motionTarget[1], motionTarget[2]);
        if (uv == null) return null;
        lastMotionCamera = camera.sequence;
        return new DielectricProbe(sequence, sceneRevision, camera, signal, refinement, uv, motionPhase);
    }

    boolean matches(CameraFrame current) { return camera == current; }
    boolean capturesImages() { return stageOutput != null; }

    static Completion completion() { return completion; }

    private DielectricProbe(long sequence, long sceneRevision, CameraFrame camera, GpuTextureView signal,
            GpuTextureView refinement, Config uv, String phase) {
        this.sequence = sequence;
        this.camera = camera;
        this.phase = phase;
        this.trackedUv = uv;
        this.hasRefinement = refinement != null;
        stageOutput = STAGE_OUTPUT != null && STAGE_PHASES.contains(phase) && (MOTION != null || poseFrames == 0)
                ? Path.of(STAGE_OUTPUT).resolve(Long.toUnsignedString(sequence)) : null;
        nativePixel = Pixel.fromUv(uv, camera.width, camera.height);
        nativeGlY = camera.height - 1 - nativePixel.y;
        if (signal == null) {
            signalPixel = null;
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=no-signal cameraSequence={} phase={} uv={},{} nativePixelTopLeft={}",
                    camera.sequence, phase, uv.u, uv.v, nativePixel);
            return;
        }
        int width = signal.getWidth(0), height = signal.getHeight(0);
        signalPixel = Pixel.fromUv(uv, width, height);
        // Interface reconstruction uses the actual native pixel center; it need not
        // coincide with the UV sent to the trace. The signal's GL rows are top-first.
        double sx = (nativePixel.x + .5) * width / camera.width;
        double sy = (nativePixel.y + .5) * height / camera.height;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=coordinates sequence={} revision={} firstSequence={} cameraSequence={} phase={} uv={},{} "
                + "signalExtent={}x{} signalPixelTopLeft={} nativeExtent={}x{} nativePixelTopLeft={} nativePixelGL={},{} "
                + "nativeNearestSignal={},{} nativeBilinearBase={},{} nativeSignalCenter={},{}",
                sequence, sceneRevision, Long.toUnsignedString(uv.firstSequence), camera.sequence,
                phase, uv.u, uv.v, width, height, signalPixel,
                camera.width, camera.height, nativePixel, nativePixel.x, nativeGlY, (int) sx, (int) sy,
                (int) Math.floor(sx - .5), (int) Math.floor(sy - .5), sx, sy);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=camera sequence={} cameraSequence={} cameraToWorldRowMajor={} clipFromViewForwardZRowMajor={}",
                sequence, camera.sequence, Arrays.toString(camera.cameraToWorld()), Arrays.toString(camera.projection()));
        capture("loaded", () -> loaded(signal.texture(), width, height));
        if (refinement != null)
            capture("refinement", () -> refinement(signal.texture(), refinement.texture(), width, height, (int) sx, (int) sy));
        lightingPlane("dielectric-coarse-signal", signal.texture(), false);
        if (refinement != null) lightingPlane("dielectric-refinement-atlas", refinement.texture(), false);
    }

    // Match refinementSample in dielectric_composite: the compact palette has
    // no per-lane distance. Report its actual coarse guide, not a made-up hit.
    static float[] compactSample(float[] block, int lane, float guide) {
        if(lane<0 || lane>=16)throw new IllegalArgumentException("Invalid palette lane: "+lane);
        if(block[0]==0)return null;
        int lo=(int)block[0]-1, hi=(int)block[1];
        float t=(((int)block[2+lane/8] >>> (3*(lane%8))) & 7)/7f;
        float[] result={0,0,0,guide};
        for(int i=0;i<3;i++){
            float a=((lo >>> (8*i)) & 255)/255f, b=((hi >>> (8*i)) & 255)/255f;
            float v=a+(b-a)*t; v*=v;
            result[i]=v/Math.max(.00001f,1-v);
        }
        return result;
    }

    private void refinement(GpuTexture signal, GpuTexture atlas, int width, int height, int cellX, int cellY) {
        int cell = cellY * width + cellX;
        float pointer = atlasTexel(atlas, width, cell / 4)[cell % 4];
        String pointerNeighborhood = refinementPointerNeighborhood(atlas, width, height, cellX, cellY);
        int viewportStrideX = Math.ceilDiv(camera.width, width), viewportStrideY = Math.ceilDiv(camera.height, height);
        int strideX = viewportStrideX, strideY = viewportStrideY;
        int header = Math.ceilDiv(width * height, 4), stride = strideX * strideY;
        float[] sample = null;
        if (pointer != 0) {
            int job = (int) Math.abs(pointer) - 1;
            int capacity=(width*height-header)/(pointer<0 ? 1 : stride);
            if (Math.abs(pointer) != job + 1 || job < 0 || job >= capacity)
                throw new IllegalStateException("Invalid dielectric refinement pointer: " + pointer);
            int baseX = (2 * cellX * camera.width + width - 1) / (2 * width);
            int baseY = (2 * cellY * camera.height + height - 1) / (2 * height);
            int offsetX = nativePixel.x - baseX, offsetY = nativePixel.y - baseY;
            if (offsetX >= 0 && offsetX < strideX && offsetY >= 0 && offsetY < strideY) {
                int lane=offsetY*strideX+offsetX;
                if(pointer<0){
                    float[] block=atlasTexel(atlas,width,width*height-1-job);
                    sample=compactSample(block,lane,atlasTexel(signal,width,cell)[3]);
                }else sample=atlasTexel(atlas,width,header+job*stride+lane);
            }
        }
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=refinement sequence={} cameraSequence={} phase={} nativePixelTopLeft={} coarseCell={},{} pointer={} linearRgbSignedHitDistance={} pointerNeighborhood={} ",
                sequence, camera.sequence, phase, nativePixel, cellX, cellY, pointer, Arrays.toString(sample), pointerNeighborhood);
    }

    private static String refinementPointerNeighborhood(GpuTexture atlas, int width, int height, int centerX, int centerY) {
        int x0 = Math.max(0, centerX - 2), y0 = Math.max(0, centerY - 2);
        int x1 = Math.min(width, centerX + 3), y1 = Math.min(height, centerY + 3);
        int minMetaX = width, minMetaY = height, maxMetaX = 0, maxMetaY = 0;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int metadata = (y * width + x) / 4;
            int metaX = metadata % width, metaY = metadata / width;
            minMetaX = Math.min(minMetaX, metaX); minMetaY = Math.min(minMetaY, metaY);
            maxMetaX = Math.max(maxMetaX, metaX); maxMetaY = Math.max(maxMetaY, metaY);
        }
        int columns = maxMetaX - minMetaX + 1, rows = maxMetaY - minMetaY + 1;
        float[] packed = read(atlas, minMetaX, minMetaY, columns, rows, GL11.GL_RGBA, 4);
        var result = new StringBuilder();
        for (int y = y0; y < y1; y++) {
            if (y != y0) result.append('/');
            for (int x = x0; x < x1; x++) {
                if (x != x0) result.append(',');
                int flat = y * width + x, metadata = flat / 4;
                int offset = ((metadata / width - minMetaY) * columns + metadata % width - minMetaX) * 4 + flat % 4;
                result.append(packed[offset]);
            }
        }
        return result.toString();
    }

    private static float[] atlasTexel(GpuTexture atlas, int width, int index) {
        return read(atlas, index % width, index / width, 1, 1, GL11.GL_RGBA, 4);
    }

    private void loaded(GpuTexture signal, int width, int height) {
        int x0 = Math.max(0, signalPixel.x - 1), y0 = Math.max(0, signalPixel.y - 1);
        int x1 = Math.min(width, signalPixel.x + 2), y1 = Math.min(height, signalPixel.y + 2);
        int columns = x1 - x0;
        var values = read(signal, x0, y0, columns, y1 - y0, GL11.GL_RGBA, 4);
        var neighborhood = new ArrayList<String>();
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int offset = ((y - y0) * columns + x - x0) * 4;
                neighborhood.add(x + "," + y + ":" + Arrays.toString(Arrays.copyOfRange(values, offset, offset + 4)));
            }
        }
        int selected = ((signalPixel.y - y0) * columns + signalPixel.x - x0) * 4;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=loaded sequence={} cameraSequence={} signalPixelTopLeft={} linearRgbSignedHitDistance={} neighborhood={}",
                sequence, camera.sequence, signalPixel, Arrays.toString(Arrays.copyOfRange(values, selected, selected + 4)), neighborhood);
    }

    void interfaceBefore(RenderTarget target, String layer) {
        framebuffer("interface-before", layer, target, null);
    }

    void interfaceAfter(RenderTarget target, String layer, GpuTextureView coverage) {
        resolvedPass = coverage != null;
        framebuffer("interface-after", layer, target, coverage);
    }

    void interfaceSelection(RenderTarget target, CameraFrame drawCamera, int sections, int meshes, int visited) {
        if (!capturesImages() && !WorldFrameCapture.requested()) return;
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=glass-state sequence={} cameraSequence={} phase={} air={} localField={} presented={} refinement={} rawTarget={}",
                sequence,camera.sequence,phase,WorldAtmosphere.airView(),WorldAtmosphere.localLightFrame()!=null,
                TerrainBridge.worldPresented(),hasRefinement,trackedUv);
        var client = Minecraft.getInstance();
        var renderer = client.levelRenderer;
        var area = renderer.viewArea();
        var frustum = client.gameRenderer.mainCamera().getCullFrustum();
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=admission sequence={} phase={} visited={} sections={} meshes={} camera={} extent={}x{} target={}x{} format={} depth={}",
                sequence, phase, visited, sections, meshes, drawCamera != null, camera.width, camera.height,
                target.width, target.height, target.getColorTexture().getFormat(), target.getDepthTextureView() != null);
        if (area == null || MOTION == null || !capturesImages()) return;
        var graph = renderer.sectionOcclusionGraph();
        var visibleNow = new ArrayList<RenderSection>();
        graph.addSectionsInFrustum(frustum, visibleNow, new ArrayList<>());
        var graphEmpty = graphSet(graph, "emptySections");
        var graphLoaded = graphSet(graph, "loadedChunks");
        var point = BlockPos.containing(MOTION.x, MOTION.y, MOTION.z);
        int y = point.getY() & ~15;
        for (int dx = -16; dx <= 16; dx += 16) for (int dz = -16; dz <= 16; dz += 16) {
            var section = area.getRenderSectionAt(new BlockPos((point.getX() & ~15) + dx, y, (point.getZ() & ~15) + dz));
            if (section == null) continue;
            var mesh = section.getSectionMesh();
            var solid = mesh.getSectionDraw(ChunkSectionLayer.SOLID);
            var bindings = mesh instanceof SectionDrawBindings.Owner owner ? owner.mcvulkanrt$drawBindings() : null;
            var media = mesh instanceof CompiledTerrain terrain ? terrain.mcvulkanrt$opticalMedia().stream()
                    .map(source -> source.profileId() + ":" + source.rasterIndexCount()).toList() : java.util.List.of();
            long node = section.getSectionNode();
            var origin = section.getRenderOrigin();
            var chunk = client.level.getChunkSource().getChunk(origin.getX() >> 4, origin.getZ() >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
            boolean sourceEmpty = chunk == null || chunk.getSection(chunk.getSectionIndex(origin.getY())).hasOnlyAir();
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=section-admission sequence={} origin={} inGraph={} inFrustum={} selected={} fresh={} graphEmpty={} graphLoaded={} sourceEmpty={} mesh={} solidIndices={} solidBinding={} media={}",
                    sequence, section.getRenderOrigin(), renderer.sectionOcclusionGraph().getNode(section) != null,
                    frustum.isVisible(section.getBoundingBox()), renderer.visibleSections().contains(section), visibleNow.contains(section),
                    graphEmpty.contains(node), graphLoaded.contains(ChunkPos.fromSectionNode(node)), sourceEmpty, mesh,
                    solid == null ? 0 : solid.indexCount(), bindings != null && bindings.draw(ChunkSectionLayer.SOLID.ordinal()) != null, media);
        }
    }

    private static LongSet graphSet(SectionOcclusionGraph graph, String name) {
        try {
            var field = SectionOcclusionGraph.class.getDeclaredField(name);
            field.setAccessible(true);
            return (LongSet) field.get(graph);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    void finish(RenderTarget target) {
        image("09-world-final", target.getColorTexture());
        framebuffer("world-final", "main", target, null);
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=complete sequence={} cameraSequence={} phase={} interfacePass={} readbackOk={}",
                sequence, camera.sequence, phase, resolvedPass, readbackOk);
        completion = new Completion(sequence, readbackOk, coverage, finalRgba, trackedRgba);
        if (MOTION != null) { motionFrames++; poseFrames++; }
    }

    void image(String stage, GpuTexture source) {
        if (stageOutput == null) return;
        capture(stage, () -> writeImage(stageOutput, stage, source));
    }

    static void writeImage(Path stageOutput, String stage, GpuTexture source) {
        writeImage(stageOutput,stage,source,0,0,source.getWidth(0),source.getHeight(0));
    }
    static void writeImage(Path stageOutput,String stage,GpuTexture source,int x,int glY,int width,int height) {
            if (!(source instanceof GlTexture texture)) throw new IllegalStateException("stage capture requires OpenGL");

            var pixels = MemoryUtil.memAllocInt(Math.multiplyExact(width, height));
            try (var ignored = new PackState()) {
                GL45.glGetTextureSubImage(texture.glId(), 0, x, glY, 0, width, height, 1,
                        GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("stage readback error 0x" + Integer.toHexString(error));
                var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                int[] row = new int[width];
                for (int y = 0; y < height; y++) {
                    pixels.get((height - 1 - y) * width, row);
                    image.setRGB(0, y, width, 1, row, 0, width);
                }
                Files.createDirectories(stageOutput);
                ImageIO.write(image, "png", stageOutput.resolve(stage + ".png").toFile());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                MemoryUtil.memFree(pixels);
            }
    }

    // Debug-only exact values; PNG clips HDR gains and cannot represent reverse depth.
    // Layout: little-endian width, height, component count, then float32 GL rows.
    void lightingPlane(String stage, GpuTexture source, boolean depth) {
        if (stageOutput == null) return;
        capture(stage, () -> writePlane(stageOutput,stage,source,depth));
    }
    static void writePlane(Path stageOutput,String stage,GpuTexture source,boolean depth) {
        writePlane(stageOutput,stage,source,depth,0,0,source.getWidth(0),source.getHeight(0));
    }
    static void writePlane(Path stageOutput,String stage,GpuTexture source,boolean depth,int x,int glY,int width,int height) {
            if (!(source instanceof GlTexture texture)) throw new IllegalStateException("stage capture requires OpenGL");
            boolean unsigned=source.getFormat()==com.mojang.blaze3d.GpuFormat.RGBA32_UINT;
            if(unsigned&&depth)throw new IllegalArgumentException("An integer identity plane cannot contain depth");
            int channels = depth ? 1 : 4;
            int bytes = Math.multiplyExact(Math.multiplyExact(width, height), channels * Float.BYTES);
            int header = 3 * Integer.BYTES;
        ByteBuffer raw = MemoryUtil.memAlloc(header + bytes).order(ByteOrder.LITTLE_ENDIAN);
        try (var ignored = new PackState()) {
                raw.putInt(width).putInt(height).putInt(channels);
                GL45.glGetTextureSubImage(texture.glId(), 0, x, glY, 0, width, height, 1,
                        unsigned ? GL45.GL_RGBA_INTEGER : depth ? GL11.GL_DEPTH_COMPONENT : GL11.GL_RGBA,
                        unsigned ? GL11.GL_UNSIGNED_INT : GL11.GL_FLOAT, raw);
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("stage readback error 0x" + Integer.toHexString(error));
                Files.createDirectories(stageOutput);
                try (var file = java.nio.channels.FileChannel.open(stageOutput.resolve(stage + (unsigned?".u32":".f32")),
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.WRITE)) {
                    raw.rewind();
                    while (raw.hasRemaining()) file.write(raw);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                MemoryUtil.memFree(raw);
            }
    }

    private void framebuffer(String stage, String layer, RenderTarget target, GpuTextureView coverage) {
        capture(stage, () -> {
            if (target.width != camera.width || target.height != camera.height)
                throw new IllegalStateException("target extent " + target.width + "x" + target.height + " differs from camera");
            int x = nativePixel.x;
            float[] color = read(target.getColorTexture(), x, nativeGlY, 1, 1, GL11.GL_RGBA, 4);
            if (stage.equals("world-final")) {
                finalRgba = color;
                if (MOTION != null) trackedRgba = trackedColor(target.getColorTexture());
            }
            GpuTexture depth = target.getDepthTexture();
            Float reverseDepth = depth == null ? null : read(depth, x, nativeGlY, 1, 1, GL11.GL_DEPTH_COMPONENT, 1)[0];
            Float covered = coverage == null ? null : read(coverage.texture(), x, nativeGlY, 1, 1, GL11.GL_RED, 1)[0];
            if (coverage != null) this.coverage = covered;
            MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage={} sequence={} cameraSequence={} layer={} nativePixelTopLeft={} "
                    + "framebufferRgba={} reverseDepth={} coverage={}", stage, sequence, camera.sequence, layer, nativePixel,
                    Arrays.toString(color), reverseDepth, covered);
        });
    }

    private float[] trackedColor(GpuTexture color) {
        double x = Math.clamp(trackedUv.u * camera.width - 0.5, 0, camera.width - 1);
        double y = Math.clamp((1 - trackedUv.v) * camera.height - 0.5, 0, camera.height - 1);
        int left = (int)x, bottom = (int)y;
        int columns = Math.min(2, camera.width - left), rows = Math.min(2, camera.height - bottom);
        float[] taps = read(color, left, bottom, columns, rows, GL11.GL_RGBA, 4);
        float[] result = new float[4];
        for (int row = 0; row < rows; row++) for (int column = 0; column < columns; column++) {
            double weight = (column == 0 ? 1 - (x - left) : x - left)
                    * (row == 0 ? 1 - (y - bottom) : y - bottom);
            for (int channel = 0; channel < 4; channel++)
                result[channel] += (float)(weight * taps[(row * columns + column) * 4 + channel]);
        }
        MCVulkanRTClient.LOG.info("MC_DIELECTRIC_PROBE stage=tracked-color sequence={} phase={} uv={},{} rgba={}",
                sequence, phase, trackedUv.u, trackedUv.v, Arrays.toString(result));
        return result;
    }

    private void capture(String stage, Runnable operation) {
        try (var ignored = new PackState()) {
            operation.run();
        } catch (RuntimeException failure) {
            readbackOk = false;
            MCVulkanRTClient.LOG.warn("MC_DIELECTRIC_PROBE stage={} sequence={} cameraSequence={} readbackError={}",
                    stage, sequence, camera.sequence, failure.toString());
        }
    }

    private static float[] read(GpuTexture source, int x, int y, int width, int height, int format, int channels) {
        if (!(source instanceof GlTexture texture)) throw new IllegalStateException("readback requires an OpenGL texture");
        var result = new float[width * height * channels];
        try (var stack = MemoryStack.stackPush()) {
            var values = stack.mallocFloat(result.length);
            GL45.glGetTextureSubImage(texture.glId(), 0, x, y, 0, width, height, 1, format, GL11.GL_FLOAT, values);
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL readback error 0x" + Integer.toHexString(error));
            values.get(result);
        }
        return result;
    }

    private static final class PackState implements AutoCloseable {
        private static final int[] NAMES = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES, GL11.GL_PACK_SWAP_BYTES};
        private final int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        private final int[] saved = new int[NAMES.length];

        PackState() {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < NAMES.length; i++) {
                saved[i] = GL11.glGetInteger(NAMES[i]);
                GL11.glPixelStorei(NAMES[i], i == 0 ? 1 : 0);
            }
        }

        @Override public void close() {
            for (int i = 0; i < NAMES.length; i++) GL11.glPixelStorei(NAMES[i], saved[i]);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
        }
    }
}
