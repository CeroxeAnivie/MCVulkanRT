package top.ceroxe.mcvulkanrt.bridge.section;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;
import java.util.Objects;

/**
 * CPU-only section metadata consumed by Minecraft's visibility graph.
 *
 * <p>The RT backend owns geometry and GPU residency, so this mesh deliberately exposes no raster
 * draw ranges. Visibility and block entities must still return to the authoritative Minecraft
 * section slot after asynchronous compilation or graph propagation and join readiness break.</p>
 */
final class BridgeSectionMesh implements SectionMesh {
    private final VisibilitySet visibility;
    private final List<BlockEntity> blockEntities;

    BridgeSectionMesh(VisibilitySet visibility, List<BlockEntity> blockEntities) {
        this.visibility = Objects.requireNonNull(visibility, "visibility");
        this.blockEntities = List.copyOf(Objects.requireNonNull(blockEntities, "blockEntities"));
    }

    @Override
    public List<BlockEntity> getRenderableBlockEntities() {
        return blockEntities;
    }

    @Override
    public boolean facesCanSeeEachother(Direction direction1, Direction direction2) {
        return visibility.visibilityBetween(direction1, direction2);
    }
}
