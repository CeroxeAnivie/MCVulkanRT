package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.Direction;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Dependency-free lifecycle checks for worker-thread live owner capture. */
public final class LiveVanillaSectionTraceCaptureSelfTest {
    private LiveVanillaSectionTraceCaptureSelfTest() {
    }

    public static void main(String[] args) {
        abortClearsActiveAndCompletedState();
        completesAndConsumesExactlyOnce();
        rejectsMismatchedConsumerWithoutRetainingStaleCapture();
        replacingAnActiveSessionCannotCompleteTheOldKey();
        capturesFabricOwnerAtFinalEmitterBoundary();
        inactiveFabricConsumerIsIdentity();
        fabricConsumerObservesBeforeDelegating();
        blockOwnerCanBeReleasedAfterFailure();
    }

    private static void capturesFabricOwnerAtFinalEmitterBoundary() {
        SectionKey key = new SectionKey(20, 21, 22);
        LiveVanillaSectionTraceCapture.begin(key);
        LiveVanillaSectionTraceCapture.bindBlockOwner(3, 4, 5, 77);
        LiveVanillaSectionTraceCapture.recordFabricQuad(new PrivateFabricQuad());
        require(LiveVanillaSectionTraceCapture.recordedOwnerCountForTesting() == 1,
                "Fabric final emitter must retain one exact block owner");
        LiveVanillaSectionTraceCapture.abort();
    }

    private static void inactiveFabricConsumerIsIdentity() {
        LiveVanillaSectionTraceCapture.abort();
        Consumer<Object> delegate = ignored -> { };
        require(LiveVanillaSectionTraceCapture.wrapFabricConsumer(delegate) == delegate,
                "inactive capture must not allocate a Fabric consumer wrapper");
    }

    @SuppressWarnings("unchecked")
    private static void fabricConsumerObservesBeforeDelegating() {
        LiveVanillaSectionTraceCapture.begin(new SectionKey(30, 31, 32));
        LiveVanillaSectionTraceCapture.bindBlockOwner(1, 2, 3, 91);
        AtomicBoolean delegated = new AtomicBoolean();
        Consumer<Object> delegate = ignored -> {
            require(LiveVanillaSectionTraceCapture.recordedOwnerCountForTesting() == 1,
                    "final Fabric quad must be captured before the builder consumer runs");
            delegated.set(true);
        };
        Consumer<Object> wrapped = (Consumer<Object>) LiveVanillaSectionTraceCapture.wrapFabricConsumer(delegate);
        wrapped.accept(new PrivateFabricQuad());
        require(delegated.get(), "wrapped Fabric consumer must preserve the original consumer");
        LiveVanillaSectionTraceCapture.abort();
    }

    private static void blockOwnerCanBeReleasedAfterFailure() {
        LiveVanillaSectionTraceCapture.begin(new SectionKey(40, 41, 42));
        LiveVanillaSectionTraceCapture.bindBlockOwner(1, 1, 1, 1);
        require(LiveVanillaSectionTraceCapture.blockOwnerBoundForTesting(),
                "owner binding must be visible during one AltModel call");
        LiveVanillaSectionTraceCapture.clearBlockOwner();
        require(!LiveVanillaSectionTraceCapture.blockOwnerBoundForTesting(),
                "try/finally cleanup must release owner after a failed AltModel call");
        LiveVanillaSectionTraceCapture.abort();
    }

    public interface FakeFabricQuadView {
        ChunkSectionLayer chunkLayer();

        Direction lightFace();

        float x(int vertex);

        float y(int vertex);

        float z(int vertex);

        float u(int vertex);

        float v(int vertex);

        int color(int vertex);

        int lightmap(int vertex);
    }

    private static final class PrivateFabricQuad implements FakeFabricQuadView {
        @Override
        public ChunkSectionLayer chunkLayer() {
            return ChunkSectionLayer.CUTOUT;
        }

        @Override
        public Direction lightFace() {
            return Direction.NORTH;
        }

        @Override public float x(int vertex) { return (vertex == 2 || vertex == 3) ? 1.0F : 0.0F; }
        @Override public float y(int vertex) { return vertex >= 2 ? 1.0F : 0.0F; }
        @Override public float z(int vertex) { return 0.0F; }
        @Override public float u(int vertex) { return (vertex == 2 || vertex == 3) ? 1.0F : 0.0F; }
        @Override public float v(int vertex) { return vertex >= 2 ? 1.0F : 0.0F; }
        @Override public int color(int vertex) { return 0xff12_3456; }
        @Override public int lightmap(int vertex) { return 0x000f_000f; }
    }

    private static void abortClearsActiveAndCompletedState() {
        SectionKey key = new SectionKey(1, 2, 3);
        SectionCompiler.Results results = new SectionCompiler.Results();
        LiveVanillaSectionTraceCapture.begin(key);
        require(LiveVanillaSectionTraceCapture.active(), "begin must activate capture on the worker thread");
        LiveVanillaSectionTraceCapture.finish(key, results);
        LiveVanillaSectionTraceCapture.abort();
        require(!LiveVanillaSectionTraceCapture.active(), "abort must clear active capture");
        require(LiveVanillaSectionTraceCapture.consume(key, results) == null,
                "abort must clear unconsumed completed capture");
    }

    private static void completesAndConsumesExactlyOnce() {
        SectionKey key = new SectionKey(-7, 8, 9);
        SectionCompiler.Results results = new SectionCompiler.Results();
        LiveVanillaSectionTraceCapture.begin(key);
        LiveVanillaSectionTraceCapture.finish(key, results);
        SectionRenderTrace trace = LiveVanillaSectionTraceCapture.consume(key, results);
        require(trace != null, "matching compile result must expose its completed trace");
        require(trace.key().equals(key), "completed trace must retain section identity");
        require(trace.quads().isEmpty(), "empty compiler result must produce an empty trace");
        require(LiveVanillaSectionTraceCapture.consume(key, results) == null,
                "completed trace must be consumed exactly once");
    }

    private static void rejectsMismatchedConsumerWithoutRetainingStaleCapture() {
        SectionKey key = new SectionKey(4, 5, 6);
        SectionCompiler.Results results = new SectionCompiler.Results();
        LiveVanillaSectionTraceCapture.begin(key);
        LiveVanillaSectionTraceCapture.finish(key, results);
        require(LiveVanillaSectionTraceCapture.consume(key, new SectionCompiler.Results()) == null,
                "result identity mismatch must reject capture");
        require(LiveVanillaSectionTraceCapture.consume(key, results) == null,
                "rejected capture must not leak into a later compile on the same worker");
    }

    private static void replacingAnActiveSessionCannotCompleteTheOldKey() {
        SectionKey oldKey = new SectionKey(10, 11, 12);
        SectionKey newKey = new SectionKey(13, 14, 15);
        SectionCompiler.Results oldResults = new SectionCompiler.Results();
        LiveVanillaSectionTraceCapture.begin(oldKey);
        LiveVanillaSectionTraceCapture.begin(newKey);
        LiveVanillaSectionTraceCapture.finish(oldKey, oldResults);
        require(!LiveVanillaSectionTraceCapture.active(), "finish must always close the active session");
        require(LiveVanillaSectionTraceCapture.consume(oldKey, oldResults) == null,
                "a superseded session must never be attributed to its old key");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
