package top.ceroxe.mcvulkanrt.bridge;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.IdentityHashMap;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.resource.v1.reloader.ResourceReloaderKeys;
import net.fabricmc.fabric.api.resource.v1.reloader.SimpleReloadListener;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.RenderShape;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials.Profile;
import top.ceroxe.mcvulkanrt.bridge.OpticalBlockMaterials.Snapshot;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;

/** Loads unit-cube opt-ins and overrides for the engine's authored optical geometry. */
public final class OpticalProfileReload extends SimpleReloadListener<Snapshot> {
    private static final String MOD_ID = "mcvulkanrt";
    private static final String BLOCK_DIRECTORY = MOD_ID + "/optical_blocks";
    private static final String PRESET_DIRECTORY = MOD_ID + "/optical_presets";
    private static final String JSON = ".json";
    private static final String STAINED_FOLDER = "stained_glass/";
    private static final Identifier RELOADER_ID = Identifier.fromNamespaceAndPath(MOD_ID, "optical_profiles");

    public static void register() {
        var loader = ResourceLoader.get(PackType.CLIENT_RESOURCES);
        loader.registerReloadListener(RELOADER_ID, new OpticalProfileReload());
        // The atlas/model handoff must suspend old RT terrain before publishing new profiles.
        loader.addListenerOrdering(ResourceReloaderKeys.Client.ATLAS, RELOADER_ID);
        loader.addListenerOrdering(ResourceReloaderKeys.Client.MODELS, RELOADER_ID);
    }

    @Override protected Snapshot prepare(PreparableReloadListener.SharedState state) {
        return read(state.resourceManager());
    }

    @Override protected void apply(Snapshot snapshot, PreparableReloadListener.SharedState state) {
        OpticalBlockMaterials.publish(snapshot);
    }

    static Snapshot read(ResourceManager resources) {
        var presets = new HashMap<String, Profile>();
        for (var entry : resources.listResources(PRESET_DIRECTORY,
                id -> id.getNamespace().equals(MOD_ID) && id.getPath().endsWith(JSON)).entrySet()) {
            var file = entry.getKey();
            String id = entryPath(file, PRESET_DIRECTORY);
            if (id.startsWith(STAINED_FOLDER)) id = "stained_glass:" + id.substring(STAINED_FOLDER.length());
            var resource = entry.getValue();
            try (var input = resource.openAsReader()) {
                if (OpticalBlockMaterials.authoredPreset(id) == null) throw new IllegalArgumentException("unknown optical preset: " + id);
                presets.put(id, new Profile(id, readMedium(input, false)));
            } catch (IOException | IllegalArgumentException failure) {
                warn(file, resource, failure);
            }
        }

        var additional = new IdentityHashMap<Block, Profile>();
        for (var entry : resources.listResources(BLOCK_DIRECTORY, id -> id.getPath().endsWith(JSON)).entrySet()) {
            var file = entry.getKey();
            var resource = entry.getValue();
            try (var input = resource.openAsReader()) {
                String path = entryPath(file, BLOCK_DIRECTORY);
                if (path.isEmpty()) throw new IllegalArgumentException("missing block path");
                var id = Identifier.fromNamespaceAndPath(file.getNamespace(), path);
                var block = BuiltInRegistries.BLOCK.getOptional(id)
                        .orElseThrow(() -> new IllegalArgumentException("unknown block: " + id));
                if (OpticalBlockMaterials.authoredBlock(block) != null) {
                    throw new IllegalArgumentException("block already uses an authored preset; override the preset instead");
                }
                if (block instanceof IronBarsBlock || block.getStateDefinition().getPossibleStates().stream()
                        .anyMatch(state -> state.isAir() || !state.getFluidState().isEmpty()
                                || state.hasBlockEntity() || state.getRenderShape() != RenderShape.MODEL)) {
                    throw new IllegalArgumentException("full_cube requires model-rendered states without panes, fluids, or block entities");
                }
                additional.put(block, new Profile("block:" + id, readMedium(input, true)));
            } catch (IOException | IllegalArgumentException failure) {
                warn(file, resource, failure);
            }
        }
        return OpticalBlockMaterials.buildSnapshot(presets, additional);
    }

    private static String entryPath(Identifier id, String directory) {
        return id.getPath().substring(directory.length() + 1, id.getPath().length() - JSON.length());
    }

    private static void warn(Identifier file, Resource resource, Exception failure) {
        MCVulkanRTClient.LOG.warn("Ignoring optical profile {} from pack {}: {}", file, resource.sourcePackId(), failure.getMessage());
    }

    static Medium readMedium(Reader input, boolean block) throws IOException {
        var json = new JsonReader(input);
        json.setStrictness(Strictness.STRICT);
        require(json, JsonToken.BEGIN_OBJECT, "profile must be an object");
        json.beginObject();
        float ior = Float.NaN;
        Rgb absorption = null;
        boolean cube = false;
        while (json.hasNext()) {
            switch (json.nextName()) {
                case "index_of_refraction" -> {
                    if (!Float.isNaN(ior)) throw new IllegalArgumentException("duplicate index_of_refraction");
                    ior = number(json, "index_of_refraction", 1, 4);
                }
                case "absorption" -> {
                    if (absorption != null) throw new IllegalArgumentException("duplicate absorption");
                    require(json, JsonToken.BEGIN_ARRAY, "absorption must be an array of three numbers");
                    json.beginArray();
                    absorption = new Rgb(number(json, "red absorption", 0, Float.MAX_VALUE),
                            number(json, "green absorption", 0, Float.MAX_VALUE),
                            number(json, "blue absorption", 0, Float.MAX_VALUE));
                    require(json, JsonToken.END_ARRAY, "absorption must contain exactly three numbers");
                    json.endArray();
                }
                case "geometry" -> {
                    if (!block) throw new IllegalArgumentException("a preset override cannot change its geometry");
                    if (cube) throw new IllegalArgumentException("duplicate geometry");
                    require(json, JsonToken.STRING, "geometry must be full_cube");
                    if (!json.nextString().equals("full_cube")) throw new IllegalArgumentException("geometry must be full_cube");
                    cube = true;
                }
                default -> throw new IllegalArgumentException("unknown field at " + json.getPath());
            }
        }
        json.endObject();
        require(json, JsonToken.END_DOCUMENT, "unexpected content after profile");
        if (Float.isNaN(ior) || absorption == null) throw new IllegalArgumentException("index_of_refraction and absorption are required");
        if (block && !cube) throw new IllegalArgumentException("geometry must explicitly be full_cube");
        return new Medium(absorption, ior);
    }

    private static float number(JsonReader json, String name, double min, double max) throws IOException {
        require(json, JsonToken.NUMBER, name + " must be a number");
        double value = json.nextDouble();
        if (!Double.isFinite(value) || value < min || value > max) throw new IllegalArgumentException(name + " out of range");
        return (float) value;
    }

    private static void require(JsonReader json, JsonToken token, String message) throws IOException {
        if (json.peek() != token) throw new IllegalArgumentException(message);
    }
}
