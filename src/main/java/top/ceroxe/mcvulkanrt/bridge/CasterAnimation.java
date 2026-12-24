package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.Minecraft;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;

/** Render-thread animation dependencies of a native section's caster geometry. */
final class CasterAnimation {
    private static Catalog atlasCatalog;
    private final VisibleBlockAnimations.Usage captured;
    private Catalog catalog;
    private VisibleBlockAnimations.Usage usage;
    private long[] revisions;
    private boolean unknown;
    private long unknownRevision;

    CasterAnimation(Object meshIdentity) {
        captured = meshIdentity instanceof VisibleBlockAnimations.Mesh mesh ? mesh.mcvulkanrt$animationUsage() : null;
    }
    boolean coveredBy(java.util.Set<SpriteAnimation> clocks){
        return !unknown && usage!=null && clocks.containsAll(usage.animations());
    }
    boolean moving(SpriteAnimation clock){return catalog!=null&&catalog.relevant.containsKey(clock);}

    /** Collect all demands before flushing the atlas and drawing any dirty caster pages. */
    boolean changed() {
        var finder = BlockAtlas.spriteFinder();
        if (finder == null) return false;
        if (atlasCatalog == null || atlasCatalog.all.finder() != finder) atlasCatalog = readAtlas(finder);
        return changed(atlasCatalog, TerrainBridge.cameraFrame(), VisibleBlockAnimations::mark);
    }

    boolean changed(Catalog next, Object frame, Consumer<VisibleBlockAnimations.Usage> mark) {
        if (catalog != next) {
            boolean reload = catalog != null;
            catalog = next;
            unknown = captured == null || captured.finder() != next.all.finder();
            usage = unknown ? next.all : next.filter(captured);
            if (unknown) {
                unknownRevision = next.revision(frame);
                revisions = null;
            } else {
                var animations = usage.animations();
                revisions = animations.isEmpty() ? null : new long[animations.size()];
                for (int i = 0; i < animations.size(); i++) revisions[i] = animations.get(i).revision();
            }
            if (unknown) next.markUnknown(mark);
            else if (!usage.animations().isEmpty()) mark.accept(usage);
            return reload || !usage.animations().isEmpty();
        }
        if (unknown) {
            long revision = next.revision(frame);
            if (revision == unknownRevision) return false;
            unknownRevision = revision;
            next.markUnknown(mark);
            return true;
        }
        if (revisions == null) return false;
        boolean dirty = false;
        for (int i = 0; i < revisions.length; i++) {
            long revision = usage.animations().get(i).revision();
            if (revision != revisions[i]) { revisions[i] = revision; dirty = true; }
        }
        if (dirty) mark.accept(usage);
        return dirty;
    }

    private static Catalog readAtlas(SpriteFinder finder) {
        var atlas = BlockAtlas.get(Minecraft.getInstance());
        var relevant = new ArrayList<SpriteAnimation>();
        for (var sprite : ((TextureAtlasAccessor) atlas).mcvulkanrt$sprites()) {
            var contents = sprite.contents();
            var pixels = (SpritePixels) contents;
            var animation = pixels.mcvulkanrt$animation();
            if (animation == null || TerrainOptics.isOpaqueFluidSprite(contents.name())) continue;
            boolean rgb = TerrainOptics.isStainedGlassSprite(contents.name())
                    || TerrainOptics.indexOfRefraction(contents.name()) == TerrainOptics.ICE_IOR;
            var image = pixels.mcvulkanrt$image();
            if (image == null || differs(animation.frames(), animation.columns(), contents.width(), contents.height(), rgb, image::getPixel)) {
                relevant.add(animation);
            }
        }
        return new Catalog(finder, relevant);
    }

    static boolean differs(int[] frames, int columns, int width, int height, boolean rgb, SpritePixelWriter.Pixels pixels) {
        int first = frames[0];
        int firstX = first % columns * width, firstY = first / columns * height;
        int mask = rgb ? -1 : 0xff000000;
        for (int i = 1; i < frames.length; i++) {
            int frame = frames[i];
            if (frame == first) continue;
            int x = frame % columns * width, y = frame / columns * height;
            for (int ty = 0; ty < height; ty++) for (int tx = 0; tx < width; tx++) {
                if (((pixels.get(firstX + tx, firstY + ty) ^ pixels.get(x + tx, y + ty)) & mask) != 0) return true;
            }
        }
        return false;
    }

    /** Unknown meshes share one revision scan per camera frame, limited to pixels affecting casters. */
    static final class Catalog {
        private final VisibleBlockAnimations.Usage all;
        private final IdentityHashMap<SpriteAnimation, Boolean> relevant = new IdentityHashMap<>();
        private final long[] revisions;
        private Object checkedFrame;
        private long revision;
        private long demandedRevision = -1;

        Catalog(SpriteFinder finder, List<SpriteAnimation> animations) {
            all = new VisibleBlockAnimations.Usage(finder, List.copyOf(animations));
            revisions = new long[animations.size()];
            for (int i = 0; i < revisions.length; i++) {
                var animation = animations.get(i);
                relevant.put(animation, Boolean.TRUE);
                revisions[i] = animation.revision();
            }
        }

        VisibleBlockAnimations.Usage filter(VisibleBlockAnimations.Usage usage) {
            var animations = usage.animations().stream().filter(relevant::containsKey).toList();
            return new VisibleBlockAnimations.Usage(all.finder(), animations);
        }

        void markUnknown(Consumer<VisibleBlockAnimations.Usage> mark) {
            if (demandedRevision == revision || all.animations().isEmpty()) return;
            mark.accept(all);
            demandedRevision = revision;
        }

        long revision(Object frame) {
            if (frame != null && checkedFrame == frame) return revision;
            checkedFrame = frame;
            boolean changed = false;
            for (int i = 0; i < revisions.length; i++) {
                long current = all.animations().get(i).revision();
                if (current != revisions[i]) { revisions[i] = current; changed = true; }
            }
            if (changed) revision++;
            return revision;
        }
    }
}
