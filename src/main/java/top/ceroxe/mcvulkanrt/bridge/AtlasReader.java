package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import top.ceroxe.mcvulkanrt.AtlasReadEvent;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Borrow native sprite placement; copy only used opacity tiles, never the padded color atlas. */
public final class AtlasReader implements AutoCloseable {
    private static final AtomicLong NEXT_ID = new AtomicLong(2);
    private GpuTexture source;
    private long epoch;
    private int width, height, gridWidth;
    private List<Tile> tiles = List.of();
    private Tile[] grid = new Tile[0];
    private final Map<TerrainMesh, Tile[]> meshTiles = new WeakHashMap<>();
    private final Map<TerrainMesh, Tile[]> meshUsedTiles = new WeakHashMap<>();
    private final LinkedHashSet<Tile> selected = new LinkedHashSet<>();
    private final LinkedHashSet<Tile> dirty = new LinkedHashSet<>();

    public long generation() { return epoch; }

    public boolean poll(TerrainFrame terrain) {
        var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        GpuTexture current = atlas.getTexture();
        if (current != source) {
            close(); source = current;
            width = current.getWidth(0); height = current.getHeight(0);
            gridWidth = (width + 15) / 16;
            grid = new Tile[Math.multiplyExact(gridWidth, (height + 15) / 16)];
            var entries = new ArrayList<Tile>();
            for (var sprite : ((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()) {
                Tile tile = new Tile(NEXT_ID.getAndIncrement(), sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1(),
                        Math.round(sprite.getU0() * width), Math.round(sprite.getV0() * height),
                        sprite.contents().width(), sprite.contents().height(), sprite.isAnimated() && !sprite.transparency().isOpaque());
                entries.add(tile);
                for (int y = tile.y / 16; y <= (tile.y + tile.height - 1) / 16; y++) {
                    for (int x = tile.x / 16; x <= (tile.x + tile.width - 1) / 16; x++) grid[y * gridWidth + x] = tile;
                }
            }
            tiles = List.copyOf(entries);
        }
        if (source.isClosed() || source.getFormat() != GpuFormat.RGBA8_UNORM) return false;
        selected.clear();
        for (var section : terrain.sections()) {
            if (section.mesh().cutout) java.util.Collections.addAll(selected,
                    meshUsedTiles.computeIfAbsent(section.mesh(), mesh ->
                            new LinkedHashSet<>(java.util.Arrays.asList(mapping(mesh))).toArray(Tile[]::new)));
        }
        long now = System.nanoTime();
        boolean ready = true;
        for (Tile tile : selected) {
            if (!tile.pending && (tile.rgba == null || tile.animated && now - tile.lastRead > 1_000_000_000L)) schedule(tile, now);
            if (tile.rgba == null) ready = false;
        }
        return ready;
    }

    public Tile[] mapping(TerrainMesh mesh) {
        return meshTiles.computeIfAbsent(mesh, value -> {
            Tile[] result = new Tile[value.vertexCount / 4];
            ByteBuffer vertices = value.vertices();
            for (int q = 0; q < result.length; q++) {
                float u = 0, v = 0;
                for (int i = 0; i < 4; i++) { int p = (q * 4 + i) * 28; u += vertices.getFloat(p + 16); v += vertices.getFloat(p + 20); }
                result[q] = find(u * .25f, v * .25f);
            }
            return result;
        });
    }

    private Tile find(float u, float v) {
        int x = Math.clamp((int)(u * width) / 16, 0, gridWidth - 1);
        int y = Math.clamp((int)(v * height) / 16, 0, (height + 15) / 16 - 1);
        Tile tile = grid[y * gridWidth + x];
        if (tile != null && tile.contains(u, v)) return tile;
        // Handles sub-16px/custom resource-pack sprites that share a grid cell.
        for (Tile candidate : tiles) if (candidate.contains(u, v)) return candidate;
        throw new IllegalStateException("No native sprite covers cutout quad UV " + u + "," + v);
    }

    public boolean publish(SceneTransaction.Builder transaction) {
        for (Tile tile : dirty) {
            transaction.upsert(TextureAsset.builder(tile.id, tile.width, tile.height)
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
                    .colorSpace(TextureAsset.ColorSpace.LINEAR).pixelsRgba8(tile.rgba).build());
            if (!tile.published) {
                transaction.upsert(MaterialAsset.builder(tile.id).baseColorTextureId(tile.id).doubleSided(true)
                        .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED)
                        .blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).build());
            }
        }
        return !dirty.isEmpty();
    }

    public void accepted() {
        for (Tile tile : dirty) tile.published = true;
        dirty.clear();
    }

    private void schedule(Tile tile, long now) {
        int bytes = Math.multiplyExact(Math.multiplyExact(tile.width, tile.height), 4);
        long requestEpoch = epoch;
        GpuBuffer readback = RenderSystem.getDevice().createBuffer(() -> "MCVulkanRT opacity tile",
                GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, bytes);
        tile.pending = true; tile.lastRead = now;
        var submitEvent = new AtlasReadEvent("tile-copy-submit", tile.width, tile.height);
        submitEvent.begin();
        try {
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(source, readback, 0, () -> {
                var mapEvent = new AtlasReadEvent("tile-map-alpha", tile.width, tile.height);
                mapEvent.begin();
                try (readback; var mapped = readback.map(true, false)) {
                    if (epoch != requestEpoch) return;
                    ByteBuffer data = mapped.data().duplicate();
                    if (tile.rgba != null && sameAlpha(data, tile.rgba)) return;
                    byte[] rgba = new byte[bytes]; data.get(rgba);
                    for (int i = 0; i < bytes; i += 4) rgba[i] = rgba[i + 1] = rgba[i + 2] = (byte)255;
                    tile.rgba = rgba;
                    dirty.add(tile);
                } catch (RuntimeException failure) {
                    if (epoch == requestEpoch) tile.rgba = null;
                    MCVulkanRTClient.LOG.warn("Opacity tile readback failed; native terrain remains active", failure);
                } finally {
                    mapEvent.end(); mapEvent.commit();
                    if (epoch == requestEpoch) tile.pending = false;
                }
            }, 0, tile.x, tile.y, tile.width, tile.height);
        } catch (RuntimeException failure) { readback.close(); tile.pending = false; throw failure; }
        finally { submitEvent.end(); submitEvent.commit(); }
    }

    private static boolean sameAlpha(ByteBuffer data, byte[] previous) {
        int start = data.position();
        for (int i = 3; i < previous.length; i += 4) if (data.get(start + i) != previous[i]) return false;
        return true;
    }

    public static final class Tile {
        public final long id;
        public final float u0, v0, u1, v1;
        private final int x, y, width, height;
        private final boolean animated;
        private byte[] rgba;
        private boolean pending, published;
        private long lastRead;
        private Tile(long id, float u0, float v0, float u1, float v1, int x, int y, int width, int height, boolean animated) {
            this.id = id; this.u0 = u0; this.v0 = v0; this.u1 = u1; this.v1 = v1;
            this.x = x; this.y = y; this.width = width; this.height = height; this.animated = animated;
        }
        private boolean contains(float u, float v) { return u >= u0 && u <= u1 && v >= v0 && v <= v1; }
    }

    @Override public void close() {
        epoch++; source = null; tiles = List.of(); grid = new Tile[0];
        meshTiles.clear(); meshUsedTiles.clear(); selected.clear(); dirty.clear();
    }
}
