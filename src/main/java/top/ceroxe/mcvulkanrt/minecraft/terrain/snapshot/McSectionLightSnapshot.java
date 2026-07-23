package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;

/**
 * Owner-thread copy of the 3x3x3 light pages touched by a CFR RenderSectionRegion.
 * Missing pages remain explicit and are resolved through Vanilla with counted fallback.
 */
public final class McSectionLightSnapshot {
    public static final int BLOCK_MASK = 0x0F;
    public static final int SKY_SHIFT = 4;
    public static final int BLOCK_FALLBACK = 1 << 8;
    public static final int SKY_FALLBACK = 1 << 9;
    private static final int GRID = 3;
    private static final int PAGE_COUNT = GRID * GRID * GRID;

    private final SectionKey center;
    private final NibblePage[] skyPages;
    private final NibblePage[] blockPages;
    private final int missingSkyPages;
    private final int missingBlockPages;

    private McSectionLightSnapshot(SectionKey center, NibblePage[] skyPages, NibblePage[] blockPages) {
        this.center = center;
        this.skyPages = skyPages;
        this.blockPages = blockPages;
        this.missingSkyPages = countMissing(skyPages);
        this.missingBlockPages = countMissing(blockPages);
    }

    public static McSectionLightSnapshot capture(SectionKey center, RenderSectionRegion region) {
        return captureView(center, region, new CaptureCache());
    }

    static McSectionLightSnapshot captureView(SectionKey center, BlockAndTintGetter level) {
        return captureView(center, level, new CaptureCache());
    }

    static McSectionLightSnapshot captureView(
            SectionKey center,
            BlockAndTintGetter level,
            CaptureCache cache
    ) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(cache, "cache");
        var lightEngine = level.getLightEngine();
        cache.bind(lightEngine);
        LayerLightEventListener sky = lightEngine.getLayerListener(LightLayer.SKY);
        LayerLightEventListener block = lightEngine.getLayerListener(LightLayer.BLOCK);
        NibblePage[] skyPages = new NibblePage[PAGE_COUNT];
        NibblePage[] blockPages = new NibblePage[PAGE_COUNT];
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int index = pageIndex(dx, dy, dz);
                    SectionPos pos = SectionPos.of(center.x() + dx, center.y() + dy, center.z() + dz);
                    skyPages[index] = cache.page(pos, true, sky);
                    blockPages[index] = cache.page(pos, false, block);
                }
            }
        }
        return new McSectionLightSnapshot(center, skyPages, blockPages);
    }

    /** One owner-thread cache for one LevelExtractor extraction. */
    public static final class CaptureCache {
        private final Long2ObjectOpenHashMap<NibblePage> skyPages = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<NibblePage> blockPages = new Long2ObjectOpenHashMap<>();
        private Object lightEngineIdentity;

        public CaptureCache() {
        }

        private void bind(Object lightEngine) {
            if (lightEngineIdentity == null) {
                lightEngineIdentity = Objects.requireNonNull(lightEngine, "lightEngine");
            } else if (lightEngineIdentity != lightEngine) {
                throw new IllegalStateException(
                        "light capture cache cannot cross LevelLightEngine generations"
                );
            }
        }

        private NibblePage page(SectionPos position, boolean sky, LayerLightEventListener listener) {
            long sectionNode = SectionPos.asLong(position.x(), position.y(), position.z());
            Long2ObjectOpenHashMap<NibblePage> pages = sky ? skyPages : blockPages;
            NibblePage existing = pages.get(sectionNode);
            if (existing != null) {
                return existing;
            }
            NibblePage captured = NibblePage.copyOf(listener.getDataLayerData(position));
            pages.put(sectionNode, captured);
            return captured;
        }

        int capturedPageCount() {
            return skyPages.size() + blockPages.size();
        }
    }

    static McSectionLightSnapshot uniform(SectionKey center, int sky, int block) {
        NibblePage[] skyPages = new NibblePage[PAGE_COUNT];
        NibblePage[] blockPages = new NibblePage[PAGE_COUNT];
        for (int index = 0; index < PAGE_COUNT; index++) {
            skyPages[index] = NibblePage.uniform(sky);
            blockPages[index] = NibblePage.uniform(block);
        }
        return new McSectionLightSnapshot(center, skyPages, blockPages);
    }

    public int sample(BlockAndTintGetter fallbackLevel, BlockPos pos) {
        int dx = SectionPos.blockToSectionCoord(pos.getX()) - center.x();
        int dy = SectionPos.blockToSectionCoord(pos.getY()) - center.y();
        int dz = SectionPos.blockToSectionCoord(pos.getZ()) - center.z();
        if (dx < -1 || dx > 1 || dy < -1 || dy > 1 || dz < -1 || dz > 1) {
            throw new IndexOutOfBoundsException("light sample outside captured 3x3x3 region: " + pos);
        }
        int index = pageIndex(dx, dy, dz);
        int localX = SectionPos.sectionRelative(pos.getX());
        int localY = SectionPos.sectionRelative(pos.getY());
        int localZ = SectionPos.sectionRelative(pos.getZ());
        int flags = 0;
        int sky = skyPages[index].get(localX, localY, localZ);
        if (sky < 0) {
            sky = fallbackLevel.getBrightness(LightLayer.SKY, pos);
            flags |= SKY_FALLBACK;
        }
        int block = blockPages[index].get(localX, localY, localZ);
        if (block < 0) {
            block = fallbackLevel.getBrightness(LightLayer.BLOCK, pos);
            flags |= BLOCK_FALLBACK;
        }
        return checkedNibble(block, "block")
                | (checkedNibble(sky, "sky") << SKY_SHIFT)
                | flags;
    }

    public int missingSkyPages() {
        return missingSkyPages;
    }

    public int missingBlockPages() {
        return missingBlockPages;
    }

    private static int checkedNibble(int value, String channel) {
        if (value < 0 || value > 15) {
            throw new IllegalStateException(channel + " light outside [0,15]: " + value);
        }
        return value;
    }

    private static int pageIndex(int dx, int dy, int dz) {
        return dx + 1 + (dy + 1) * GRID + (dz + 1) * GRID * GRID;
    }

    private static int countMissing(NibblePage[] pages) {
        int count = 0;
        for (NibblePage page : pages) {
            if (!page.present) {
                count++;
            }
        }
        return count;
    }

    private static final class NibblePage {
        private static final NibblePage MISSING = new NibblePage(false, 0, null);
        private final boolean present;
        private final int uniform;
        private final byte[] packed;

        private NibblePage(boolean present, int uniform, byte[] packed) {
            this.present = present;
            this.uniform = uniform;
            this.packed = packed;
        }

        static NibblePage copyOf(DataLayer source) {
            if (source == null) {
                return MISSING;
            }
            if (source.isDefinitelyHomogenous()) {
                return uniform(source.get(0, 0, 0));
            }
            DataLayer copy = source.copy();
            return new NibblePage(true, 0, copy.getData());
        }

        static NibblePage uniform(int value) {
            return new NibblePage(true, checkedNibble(value, "uniform"), null);
        }

        int get(int x, int y, int z) {
            if (!present) {
                return -1;
            }
            if (packed == null) {
                return uniform;
            }
            int voxel = y << 8 | z << 4 | x;
            int value = Byte.toUnsignedInt(packed[voxel >>> 1]);
            return value >>> ((voxel & 1) << 2) & 0x0F;
        }
    }
}
