package top.ceroxe.mcvulkanrt.mixin;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.SectionUniformBatch;
import static org.junit.jupiter.api.Assertions.*;

class SectionUniformRedirectTest {
    private static final class Selection extends TerrainSelectionMixin {
        final ChunkSectionsToRender chunks = new ChunkSectionsToRender(null, new EnumMap<>(ChunkSectionLayer.class), 0, null);
        Matrix4fc preparedView;
        int preparations;

        @Override public ChunkSectionsToRender prepareChunkRenders(Matrix4fc view) {
            preparations++;
            preparedView = view;
            return chunks;
        }
    }

    private static Method handler(String name, Class<?>... parameters) throws ReflectiveOperationException {
        var method = TerrainSelectionMixin.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    @Test void constructorRedirectReturnsOneNonNullMarkerAndOnlyRealInputsReachUpload() throws ReflectiveOperationException {
        var target = new Selection();
        var stage = handler("mcvulkanrt$stageSection", Matrix4fc.class, int.class, int.class, int.class,
                float.class, int.class, int.class);
        var add = handler("mcvulkanrt$stagedSection", List.class, Object.class);
        var count = handler("mcvulkanrt$sectionCount", List.class);
        var toArray = handler("mcvulkanrt$stagedInfos", List.class, Object[].class);
        var unusedList = new ArrayList<ChunkSectionInfo>();
        var view = new Matrix4f().rotationXYZ(.1f, -.3f, .5f);
        var snapshot = new Matrix4f(view);
        var field = TerrainSelectionMixin.class.getDeclaredField("mcvulkanrt$sectionInputs");
        field.setAccessible(true);
        var batch = (SectionUniformBatch) field.get(target);
        batch.begin(view);
        var matrixMarker = handler("mcvulkanrt$sectionView", Matrix4fc.class);
        ChunkSectionInfo marker = null;
        var expected = ByteBuffer.allocateDirect(2 * 96).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 2; i++) {
            var result = (ChunkSectionInfo) stage.invoke(target, matrixMarker.invoke(target, view),
                    16 * i, -32, 48, .25f + i, 2048, 1024);
            // The transformed NEW instruction throws before List.add if its handler returns null.
            assertNotNull(result, "constructor redirects must return non-null even when List.add ignores the value");
            if (i == 0) marker = result;
            assertSame(marker, result, "the marker must be shared, with no per-section allocation");
            assertEquals(true, add.invoke(target, unusedList, result));
            assertTrue(unusedList.isEmpty());
            assertEquals(i + 1, count.invoke(target, unusedList));
            new ChunkSectionInfo(snapshot, 16 * i, -32, 48, .25f + i, 2048, 1024).write(expected);
            view.rotateY(.7f);
        }
        assertSame(SectionUniformBatch.NO_INFOS,
                toArray.invoke(target, unusedList, (Object) new ChunkSectionInfo[0]));
        var actual = ByteBuffer.allocateDirect(expected.capacity()).order(expected.order());
        batch.write(0, actual);
        batch.write(1, actual);
        assertEquals(expected.position(0), actual.position(0));
        assertNotSame(marker, batch.lastUniform(), "storage must retain the real last input, never the marker");
    }

    @Test void reusesThePreparedChunksAtTheOriginalFrameGraphCall() throws ReflectiveOperationException {
        var target = new Selection();
        var state = new LevelRenderState();
        var stateField = TerrainSelectionMixin.class.getDeclaredField("levelRenderState");
        stateField.setAccessible(true);
        stateField.set(target, state);

        handler("mcvulkanrt$prepareChunksBeforeFrameGraph").invoke(target);
        var view = state.cameraRenderState.viewRotationMatrix;
        assertSame(view, target.preparedView);
        assertSame(target.chunks, handler("takePreparedChunks", LevelRenderer.class, Matrix4fc.class).invoke(target, null, view));
        assertEquals(1, target.preparations);
        var preparedChunks = TerrainSelectionMixin.class.getDeclaredField("mcvulkanrt$preparedChunks");
        preparedChunks.setAccessible(true);
        assertNull(preparedChunks.get(target));
    }
}
