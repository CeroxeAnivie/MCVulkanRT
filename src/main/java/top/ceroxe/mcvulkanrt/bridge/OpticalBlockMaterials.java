package top.ceroxe.mcvulkanrt.bridge;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Authored optical presets. Extinction is in inverse blocks, not texture opacity. */
public final class OpticalBlockMaterials {
    record Profile(String id, Medium medium) {}

    static final Profile GLASS = profile("glass", 1.52f, .012f, .012f, .012f);
    static final Profile ICE = profile("ice", 1.31f, .025f, .018f, .012f);
    static final Profile HONEY = profile("honey", 1.49f, .32f, .12f, .025f);
    static final Profile SLIME = profile("slime", 1.38f, .14f, .035f, .21f);
    private static final Profile[] STAINED = new Profile[DyeColor.values().length];
    private static final Map<String, Profile> PRESETS;
    private static final Set<String> GLASS_PRESETS;
    private static volatile Snapshot active;

    static {
        var presets = new HashMap<String, Profile>();
        for (var preset : new Profile[]{GLASS, ICE, HONEY, SLIME}) presets.put(preset.id(), preset);
        var glass = new HashSet<String>();
        glass.add(GLASS.id());
        for (DyeColor color : DyeColor.values()) {
            int rgb = color.getTextureDiffuseColor();
            STAINED[color.ordinal()] = profile("stained_glass:" + color.getName(), 1.52f,
                    glassExtinction((rgb >>> 16) & 255), glassExtinction((rgb >>> 8) & 255), glassExtinction(rgb & 255));
            presets.put(STAINED[color.ordinal()].id(), STAINED[color.ordinal()]);
            glass.add(STAINED[color.ordinal()].id());
        }
        PRESETS = Map.copyOf(presets);
        GLASS_PRESETS = Set.copyOf(glass);
    }

    private OpticalBlockMaterials() {}

    static Profile forBlock(BlockState state) {
        // Unpinned callers use only authored defaults, never a moving reload snapshot.
        return authoredBlock(state.getBlock());
    }

    static Profile authoredBlock(Block block) {
        // Extended pane states can move or replace parts at mesh emission time. Their emitted
        // quads still cast shadows; a second boundary built from four vanilla arms would be wrong.
        if (block instanceof IronBarsBlock && !PaneProperties.VANILLA.containsAll(block.getStateDefinition().getProperties())) return null;
        if (block == Blocks.GLASS || block == Blocks.GLASS_PANE) return GLASS;
        if (block == Blocks.ICE || block == Blocks.FROSTED_ICE) return ICE;
        if (block == Blocks.HONEY_BLOCK) return HONEY;
        if (block == Blocks.SLIME_BLOCK) return SLIME;
        if (block instanceof StainedGlassBlock stained) return STAINED[stained.getColor().ordinal()];
        if (block instanceof StainedGlassPaneBlock stained) return STAINED[stained.getColor().ordinal()];
        // Vanilla packed/blue ice and tinted glass block light; don't infer volume from their names.
        return null;
    }

    static Profile authoredPreset(String id) { return PRESETS.get(id); }

    /** Resource packs can change optical constants without changing a glass block or pane's preset identity. */
    public static boolean isGlassPreset(String id) { return GLASS_PRESETS.contains(id); }

    /** Pin this once per terrain compiler so every section it produces uses the same generation. */
    public static Snapshot snapshot() {
        var current = active;
        return current == null ? Defaults.SNAPSHOT : current;
    }

    private static final class Defaults {
        private static final Snapshot SNAPSHOT = buildSnapshot(Map.of(), Map.of());
    }

    // Preset classification does not require Minecraft's block registry to be bootstrapped.
    private static final class PaneProperties {
        static final Set<net.minecraft.world.level.block.state.properties.Property<?>> VANILLA = Set.of(
                IronBarsBlock.NORTH, IronBarsBlock.SOUTH, IronBarsBlock.EAST, IronBarsBlock.WEST, IronBarsBlock.WATERLOGGED);
    }

    static void publish(Snapshot next) { active = next; }

    static Snapshot buildSnapshot(Map<String, Profile> presets, Map<Block, Profile> additional) {
        var profiles = new IdentityHashMap<Block, Profile>();
        for (Block block : BuiltInRegistries.BLOCK) {
            var authored = authoredBlock(block);
            if (authored != null) profiles.put(block, presets.getOrDefault(authored.id(), authored));
        }
        profiles.putAll(additional);
        return new Snapshot(profiles, new IdentityHashMap<>(additional));
    }

    /** Immutable after publication. A lookup is one identity-map probe and allocates nothing. */
    public static final class Snapshot {
        private final IdentityHashMap<Block, Profile> profiles;
        private final IdentityHashMap<Block, Profile> packCubes;
        private Snapshot(IdentityHashMap<Block, Profile> profiles, IdentityHashMap<Block, Profile> packCubes) {
            this.profiles = profiles;
            this.packCubes = packCubes;
        }

        public boolean hasPackCubes() { return !packCubes.isEmpty(); }
        BlockState rasterState(BlockState state) {
            return !state.isAir() && packCubes.containsKey(state.getBlock()) ? Blocks.AIR.defaultBlockState() : state;
        }
        Profile forBlock(BlockState state) { return profiles.get(state.getBlock()); }
    }

    static boolean isPane(BlockState state) {
        return state.getBlock() == Blocks.GLASS_PANE || state.getBlock() instanceof StainedGlassPaneBlock;
    }

    static int paneMask(BlockState state) {
        return OpticalMediumGeometry.paneMask(state.getValue(IronBarsBlock.NORTH), state.getValue(IronBarsBlock.SOUTH),
                state.getValue(IronBarsBlock.WEST), state.getValue(IronBarsBlock.EAST));
    }

    private static Profile profile(String id, float ior, float r, float g, float b) {
        return new Profile(id, new Medium(new Rgb(r, g, b), ior));
    }

    private static float glassExtinction(int color) {
        // A strongly colored unit block remains transmissive. A pane uses the same bulk material.
        return (float) -Math.log(TerrainOptics.stainedUnitTransmission(color));
    }
}
