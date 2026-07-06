package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Objects;

/**
 * 帧末 renderer update loop 给 RTCore 的窄输入。
 *
 * <p>RTCore 只能消费这个不可变结果，不能回头读取 hook pending set，也不能持有
 * Minecraft chunk/block 对象。后续 BLAS/TLAS builder 会从这里拿本帧新增 mesh 和
 * removed section key。</p>
 */
public record RendererFrameUpdate(
        SceneUpdateBatch batch,
        SectionMaterialCache.ApplyResult materialResult,
        SectionGeometryCache.ApplyResult geometryResult,
        SectionMeshCache.ApplyResult meshResult,
        RendererFrameState frameState
) {
    public RendererFrameUpdate(
            SceneUpdateBatch batch,
            SectionMaterialCache.ApplyResult materialResult,
            SectionGeometryCache.ApplyResult geometryResult,
            SectionMeshCache.ApplyResult meshResult
    ) {
        this(batch, materialResult, geometryResult, meshResult, RendererFrameState.unavailable());
    }

    public RendererFrameUpdate {
        batch = Objects.requireNonNull(batch, "batch");
        frameState = frameState == null ? RendererFrameState.unavailable() : frameState;
        if (batch.hasChanges()) {
            materialResult = Objects.requireNonNull(materialResult, "materialResult");
            geometryResult = Objects.requireNonNull(geometryResult, "geometryResult");
            meshResult = Objects.requireNonNull(meshResult, "meshResult");
        } else if (materialResult != null || geometryResult != null || meshResult != null) {
            throw new IllegalArgumentException("empty frame update must not carry cache apply results");
        }
    }

    public static RendererFrameUpdate empty(SceneUpdateBatch batch) {
        return empty(batch, RendererFrameState.unavailable());
    }

    public static RendererFrameUpdate empty(SceneUpdateBatch batch, RendererFrameState frameState) {
        return new RendererFrameUpdate(batch, null, null, null, frameState);
    }

    public boolean hasChanges() {
        return batch.hasChanges();
    }
}
