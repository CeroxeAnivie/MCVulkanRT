package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.rt.renderer.api.TextureAsset;

/** Adversarial generation, coalescing, backpressure and rollback checks for animation debt. */
public final class RtSceneTextureUpdateQueueSelfTestCases {
    private RtSceneTextureUpdateQueueSelfTestCases() {
    }

    public static void runAll() {
        coalescingAndCapacityAreExact();
        generationAndRollbackPreserveTheNewestOwner();
    }

    private static void coalescingAndCapacityAreExact() {
        RtSceneTextureUpdateQueue queue = new RtSceneTextureUpdateQueue(2);
        TextureAsset first = texture(1L, 1);
        TextureAsset replacement = texture(1L, 2);
        TextureAsset second = texture(2L, 3);
        check(queue.offer(7L, first) && queue.offer(7L, replacement)
                        && queue.offer(7L, second) && !queue.offer(7L, texture(3L, 4)),
                "texture update queue did not enforce latest-by-ID capacity");
        check(queue.size() == 2 && queue.maximumSize() == 2 && queue.coalesced() == 1L
                        && queue.backpressure() == 1L,
                "texture update queue metrics diverged from its bounded owners");
        check(queue.drain(8L, 2).textures().length == 0 && queue.size() == 2,
                "wrong resource generation consumed animation debt");
        RtSceneTextureUpdateQueue.Drain drain = queue.drain(7L, 1);
        check(drain.resourceGeneration() == 7L && drain.textures().length == 1
                        && queue.size() == 1,
                "bounded animation drain consumed the wrong amount");
        queue.clear();
        check(queue.size() == 0, "texture queue clear retained animation debt");
    }

    private static void generationAndRollbackPreserveTheNewestOwner() {
        RtSceneTextureUpdateQueue queue = new RtSceneTextureUpdateQueue(2);
        TextureAsset old = texture(1L, 1);
        check(queue.offer(10L, old), "initial animation update was rejected");
        RtSceneTextureUpdateQueue.Drain drained = queue.drain(10L, 2);
        TextureAsset newer = texture(1L, 2);
        check(queue.offer(10L, newer), "newer animation phase was rejected");
        queue.requeueIfAbsent(drained.resourceGeneration(), drained.textures());
        RtSceneTextureUpdateQueue.Drain latest = queue.drain(10L, 2);
        check(latest.textures().length == 1 && latest.textures()[0] == newer,
                "rollback overwrote a newer animation phase");

        check(queue.offer(11L, texture(2L, 3)), "replacement generation was rejected");
        check(queue.offer(12L, texture(3L, 4)) && queue.staleGenerations() == 1L,
                "resource generation switch did not retire stale animation debt");
        queue.requeueIfAbsent(11L, new TextureAsset[]{texture(2L, 5)});
        RtSceneTextureUpdateQueue.Drain current = queue.drain(12L, 2);
        check(current.textures().length == 1 && current.textures()[0].id() == 3L,
                "stale rollback crossed into a newer resource generation");
    }

    private static TextureAsset texture(long id, int red) {
        return TextureAsset.builder(id, 1, 1)
                .pixelsRgba8(new byte[]{(byte) red, 0, 0, (byte) 255})
                .build();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
