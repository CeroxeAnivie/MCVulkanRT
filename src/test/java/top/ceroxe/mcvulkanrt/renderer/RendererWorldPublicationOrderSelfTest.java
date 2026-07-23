package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;

/** Pure core-side ordering checks for host publication causality. */
public final class RendererWorldPublicationOrderSelfTest {
    private RendererWorldPublicationOrderSelfTest() {
    }

    public static void main(String[] args) {
        RendererWorldPublicationOrder order = new RendererWorldPublicationOrder();
        require(order.accept(publication(7L, 0L)) == RendererWorldPublicationOrder.Decision.NEW_WORLD,
                "first epoch must initialize world state");
        require(order.accept(publication(7L, 1L)) == RendererWorldPublicationOrder.Decision.CURRENT_WORLD,
                "in-order successor must be accepted");
        require(order.accept(publication(7L, 1L)) == RendererWorldPublicationOrder.Decision.STALE_PUBLICATION,
                "duplicate sequence must not be applied twice");
        require(order.accept(publication(6L, 99L)) == RendererWorldPublicationOrder.Decision.STALE_WORLD,
                "late world must not overwrite current state");
        require(order.accept(publication(8L, 0L)) == RendererWorldPublicationOrder.Decision.NEW_WORLD,
                "new epoch may restart sequence at zero");
        System.out.println("RendererWorldPublicationOrderSelfTest passed");
    }

    private static RendererWorldPublication publication(long epoch, long sequence) {
        return new RendererWorldPublication(
                epoch, sequence, TerrainResidencySnapshot.empty(), List.of(), List.of(), List.of()
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
