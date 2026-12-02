package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionUniformBatchTest {
    private static ByteBuffer patterned(int size) {
        var buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        for (int i = 0; i < size; i++) buffer.put(i, (byte) (i * 13 + 19));
        return buffer;
    }

    @Test void matchesVanillaIncludingPaddingRawFloatBitsAndTheSharedViewSnapshot() {
        assertEquals(96, DynamicUniforms.CHUNK_SECTION_UBO_SIZE);
        var batch = new SectionUniformBatch();
        var view = new Matrix4f().rotationXYZ(.17f, -.23f, .51f).m30(-0.0f);
        view.m12(Float.intBitsToFloat(0x7fc23456));
        var snapshot = new Matrix4f(view);
        batch.begin(view);
        view.zero();
        int count = 1024, stride = 256, start = 3;
        var expected = patterned((count + start + 1) * stride);
        var actual = patterned(expected.capacity());
        float[] visibility = {0, -0.0f, 1, Float.intBitsToFloat(0x7fc12345), Float.POSITIVE_INFINITY};
        for (int i = 0; i < count; i++) {
            float fade = visibility[i % visibility.length];
            var vanilla = new ChunkSectionInfo(snapshot, -16 * i, Integer.MIN_VALUE + i,
                    Integer.MAX_VALUE - i, fade, 2048, 1024);
            expected.position((start + i) * stride);
            vanilla.write(expected);
            batch.add(vanilla.x(), vanilla.y(), vanilla.z(), fade, 2048, 1024);
        }
        assertEquals(count, batch.size());
        for (int i = 0; i < count; i++) {
            actual.position((start + i) * stride);
            batch.write(i, actual);
        }
        assertEquals(expected.position(0), actual.position(0));
        var last = batch.lastUniform();
        var lastBytes = patterned(stride);
        var expectedLast = patterned(stride);
        batch.write(count - 1, expectedLast);
        last.write(lastBytes);
        assertEquals(expectedLast.position(0), lastBytes.position(0));

        // Reset and grow a subsequent batch without changing the lastUniform retained by storage.
        batch.begin(view);
        assertEquals(0, batch.size());
        for (int i = 0; i < 2048; i++) batch.add(i, 0, 0, 1, 16, 16);
        var retained = patterned(stride);
        last.write(retained);
        assertEquals(lastBytes.position(0), retained.position(0));
    }
}
