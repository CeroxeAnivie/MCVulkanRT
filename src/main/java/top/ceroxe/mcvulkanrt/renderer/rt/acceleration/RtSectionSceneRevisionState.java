package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

/** Owns monotonic exact-geometry and active-scene publication revisions. */
final class RtSectionSceneRevisionState {
    private long geometry;
    private long scene;

    long geometry() {
        return geometry;
    }

    long scene() {
        return scene;
    }

    long nextGeometry() {
        return Math.incrementExact(geometry);
    }

    long advanceGeometry() {
        geometry = nextGeometry();
        return geometry;
    }

    void commitGeometry(long expectedNext) {
        long next = nextGeometry();
        if (expectedNext != next) {
            throw new IllegalStateException(
                    "geometry revision changed during publication: expected=" + expectedNext + ", actual=" + next
            );
        }
        geometry = next;
    }

    long advanceScene() {
        scene = Math.incrementExact(scene);
        return scene;
    }
}
