package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;
import top.ceroxe.mcvulkanrt.renderer.api.SceneLight;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.Objects;
import java.util.Arrays;

/**
 * One immutable batch of Minecraft facts ready for renderer-api publication.
 *
 * <p>This type intentionally carries no revision. Revisions belong exclusively to
 * {@link MinecraftRendererBridge}; a worker or hook cannot accidentally reserve a revision and
 * then lose it to cancellation/backpressure. The contained API values are already defensive
 * immutable copies, and the bridge applies the batch atomically in dependency order.</p>
 */
public record SceneDelta(
        boolean reset,
        SceneTransaction.Upserts upserts,
        SceneTransaction.Removals removals
) {
    public SceneDelta {
        upserts = Objects.requireNonNull(upserts, "upserts");
        removals = Objects.requireNonNull(removals, "removals");
    }

    public static SceneDelta empty() {
        return new SceneDelta(false, SceneTransaction.Upserts.empty(), SceneTransaction.Removals.empty());
    }

    public boolean hasChanges() {
        return reset || upserts.hasChanges() || removals.hasChanges();
    }

    public SceneTransaction withRevision(long revision) {
        return new SceneTransaction(revision, reset, upserts, removals);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SceneDelta that) || reset != that.reset || !upserts.equals(that.upserts)) {
            return false;
        }
        return Arrays.equals(ids(removals.textureIds()), ids(that.removals.textureIds()))
                && Arrays.equals(ids(removals.materialIds()), ids(that.removals.materialIds()))
                && Arrays.equals(ids(removals.meshIds()), ids(that.removals.meshIds()))
                && Arrays.equals(ids(removals.instanceIds()), ids(that.removals.instanceIds()))
                && Arrays.equals(ids(removals.lightIds()), ids(that.removals.lightIds()));
    }

    @Override
    public int hashCode() {
        int result = Boolean.hashCode(reset);
        result = 31 * result + upserts.hashCode();
        result = 31 * result + Arrays.hashCode(ids(removals.textureIds()));
        result = 31 * result + Arrays.hashCode(ids(removals.materialIds()));
        result = 31 * result + Arrays.hashCode(ids(removals.meshIds()));
        result = 31 * result + Arrays.hashCode(ids(removals.instanceIds()));
        return 31 * result + Arrays.hashCode(ids(removals.lightIds()));
    }

    private static long[] ids(java.nio.LongBuffer source) {
        long[] result = new long[source.remaining()];
        source.get(result);
        return result;
    }

    public static SceneDelta resetBatch() {
        return new SceneDelta(true, SceneTransaction.Upserts.empty(), SceneTransaction.Removals.empty());
    }
}
