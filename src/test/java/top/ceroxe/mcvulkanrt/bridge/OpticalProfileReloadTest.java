package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

class OpticalProfileReloadTest {
    private static final String BLOCKS = "assets/minecraft/mcvulkanrt/optical_blocks/";
    private static final String PRESETS = "assets/mcvulkanrt/mcvulkanrt/optical_presets/";
    private static final String CLEAR = "{\"index_of_refraction\":1.7,\"absorption\":[0,0.3,0.5]}";
    private static final String CUBE = "{\"geometry\":\"full_cube\",\"index_of_refraction\":1.4,\"absorption\":[0,1,2]}";

    @TempDir Path packs;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void highestPackWinsAndPresetOverridesKeepTheAuthoredProfileIdentity() throws IOException {
        write("low", BLOCKS + "packed_ice.json", CUBE);
        write("high", BLOCKS + "packed_ice.json", CUBE.replace("1.4", "1.8"));
        write("high", PRESETS + "glass.json", CLEAR);
        write("high", PRESETS + "stained_glass/" + DyeColor.RED.getName() + ".json", CLEAR);
        write("high", PRESETS + "water.json", CLEAR);
        try (var manager = resources("low", "high")) {
            var snapshot = OpticalProfileReload.read(manager);
            var packed = snapshot.forBlock(Blocks.PACKED_ICE.defaultBlockState());
            assertEquals("block:minecraft:packed_ice", packed.id());
            assertEquals(new Medium(new Rgb(0, 1, 2), 1.8f), packed.medium());
            var glass = snapshot.forBlock(Blocks.GLASS.defaultBlockState());
            assertEquals("glass", glass.id());
            assertEquals(new Medium(new Rgb(0, .3f, .5f), 1.7f), glass.medium());
            assertSame(glass, snapshot.forBlock(Blocks.GLASS_PANE.defaultBlockState()));
            var stained = snapshot.forBlock(Blocks.STAINED_GLASS.red().defaultBlockState());
            assertEquals("stained_glass:red", stained.id());
            assertSame(stained, snapshot.forBlock(Blocks.STAINED_GLASS_PANE.red().defaultBlockState()));
            assertSame(OpticalBlockMaterials.ICE, snapshot.forBlock(Blocks.ICE.defaultBlockState()));
            assertEquals("water", snapshot.water().id());
            assertEquals(glass.medium(), snapshot.water().medium());
        }
    }

    @Test void badFilesAreIsolatedAndDoNotActivateUnsupportedGeometry() throws IOException {
        write("low", BLOCKS + "packed_ice.json", CUBE);
        write("high", BLOCKS + "packed_ice.json", CUBE.replace("full_cube", "slab"));
        write("high", BLOCKS + "blue_ice.json", CUBE);
        write("high", BLOCKS + "glass.json", CUBE);
        write("high", BLOCKS + "iron_bars.json", CUBE);
        write("high", BLOCKS + "water.json", CUBE);
        write("high", BLOCKS + "air.json", CUBE);
        write("high", BLOCKS + "missing_block.json", CUBE);
        write("high", PRESETS + "glass.json", "{broken");
        try (var manager = resources("low", "high")) {
            var snapshot = OpticalProfileReload.read(manager);
            assertNull(snapshot.forBlock(Blocks.PACKED_ICE.defaultBlockState()));
            assertNotNull(snapshot.forBlock(Blocks.BLUE_ICE.defaultBlockState()));
            assertSame(OpticalBlockMaterials.GLASS, snapshot.forBlock(Blocks.GLASS.defaultBlockState()));
            assertNull(snapshot.forBlock(Blocks.IRON_BARS.defaultBlockState()));
            assertNull(snapshot.forBlock(Blocks.WATER.defaultBlockState()));
            assertNull(snapshot.forBlock(Blocks.AIR.defaultBlockState()));
        }
    }

    @Test void reloadingWithoutThePackRestoresDefaultsWithoutMutatingEarlierSnapshots() throws IOException {
        write("pack", BLOCKS + "packed_ice.json", CUBE);
        write("pack", PRESETS + "ice.json", CLEAR);
        var previous = OpticalBlockMaterials.snapshot();
        try (var manager = resources("pack")) {
            var withPack = OpticalProfileReload.read(manager);
            OpticalBlockMaterials.publish(withPack);
            assertSame(withPack, OpticalBlockMaterials.snapshot());
            var pinned = OpticalBlockMaterials.snapshot();
            OpticalBlockMaterials.publish(OpticalProfileReload.read(ResourceManager.Empty.INSTANCE));
            var restored = OpticalBlockMaterials.snapshot();
            assertNull(restored.forBlock(Blocks.PACKED_ICE.defaultBlockState()));
            assertSame(OpticalBlockMaterials.ICE, restored.forBlock(Blocks.FROSTED_ICE.defaultBlockState()));
            assertNotNull(pinned.forBlock(Blocks.PACKED_ICE.defaultBlockState()));
            assertEquals(1.7f, pinned.forBlock(Blocks.FROSTED_ICE.defaultBlockState()).medium().indexOfRefraction());
        } finally {
            OpticalBlockMaterials.publish(previous);
        }
    }

    @Test void numericAndStructuralValidationIsStrict() {
        for (String invalid : List.of(CLEAR, CUBE.replace("1.4", "0.99"), CUBE.replace("1.4", "4.01"),
                CUBE.replace("1.4", "1e1000"), CUBE.replace("1.4", "\"1.4\""), CUBE.replace("0,1,2", "0,-1,2"),
                CUBE.replace("0,1,2", "0,1,2,3"), CUBE.replace("0,1,2", "0,1"),
                CUBE.replace("\"geometry\":", "\"geometry\":\"full_cube\",\"geometry\":"), CUBE + " {}")) {
            assertThrows(Exception.class, () -> OpticalProfileReload.readMedium(new StringReader(invalid), true), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> OpticalProfileReload.readMedium(new StringReader(CUBE), false));
    }

    private void write(String pack, String relative, String json) throws IOException {
        var file = packs.resolve(pack).resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
    }

    private MultiPackResourceManager resources(String... names) {
        return new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(names).stream().<PackResources>map(name ->
                new PathPackResources(new PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty()),
                        packs.resolve(name))).toList());
    }
}
