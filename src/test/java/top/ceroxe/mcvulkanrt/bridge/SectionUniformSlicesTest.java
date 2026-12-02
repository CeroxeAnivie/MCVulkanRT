package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionUniformSlicesTest {
    private static final int STRIDE = 256;

    private static final class Buffer extends GpuBuffer {
        final ByteBuffer bytes;
        int slices, maps, unmaps;

        Buffer(int slots) {
            super(USAGE_UNIFORM | USAGE_MAP_WRITE, (long) slots * STRIDE);
            bytes = ByteBuffer.allocateDirect(Math.toIntExact(size())).order(ByteOrder.nativeOrder());
        }
        @Override public GpuBufferSlice slice(long offset, long length) {
            slices++;
            return super.slice(offset, length);
        }
        @Override public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            assertFalse(read);
            assertTrue(write);
            maps++;
            var range = bytes.slice(Math.toIntExact(offset), Math.toIntExact(length)).order(bytes.order());
            return new GpuBufferSlice.MappedView(new GpuBufferSlice(this, offset, length), range, () -> unmaps++);
        }
        @Override public boolean isClosed() { return false; }
        @Override public void close() {}
    }

    private static ChunkSectionInfo[] sections(int count, int frame) {
        var matrix = new Matrix4f().rotationXYZ(.1f * frame, .3f, -.9f);
        var infos = new ChunkSectionInfo[count];
        for (int i = 0; i < count; i++) {
            infos[i] = new ChunkSectionInfo(matrix, -16 * i, 16 * frame, 16 * i, i / (float) count, 2048, 1024);
        }
        return infos;
    }

    // The MC 26.2 writeUniforms loop, against a buffer that counts real slice requests.
    private static void vanilla(Buffer buffer, int first, ChunkSectionInfo[] infos) {
        try (var map = buffer.slice((long) first * STRIDE, (long) infos.length * STRIDE).map(false, true)) {
            for (int i = 0; i < infos.length; i++) {
                buffer.slice((long) (first + i) * STRIDE, STRIDE);
                map.data().position(i * STRIDE);
                infos[i].write(map.data());
            }
        }
    }

    @Test void stableSlotsReuseDescriptorsWhileUploadingEveryChangedByte() {
        int count = 1024, first = 3;
        var expected = new Buffer(first + count + 1);
        var actual = new Buffer(first + count + 1);
        var cache = new SectionUniformSlices();
        var old = new GpuBufferSlice[count];
        var current = new GpuBufferSlice[count];
        var initial = sections(count, 1);
        var moved = sections(count, 2);
        vanilla(expected, first, initial);
        cache.write(actual, first, STRIDE, initial, old);
        assertEquals(expected.bytes, actual.bytes);
        assertEquals(count + 1, actual.slices);
        actual.slices = expected.slices = 0;
        vanilla(expected, first, moved);
        cache.write(actual, first, STRIDE, moved, current);
        assertEquals(expected.bytes, actual.bytes);
        assertEquals(1025, expected.slices);
        assertEquals(1, actual.slices);
        assertEquals(2, actual.maps);
        assertEquals(actual.maps, actual.unmaps);
        for (int i = 0; i < count; i++) {
            assertSame(old[i], current[i]);
            assertEquals(new GpuBufferSlice(actual, (long) (first + i) * STRIDE, STRIDE), current[i]);
        }
    }

    @Test void rotationAndOffsetChangesSelectTheCorrectPhysicalSlot() {
        var cache = new SectionUniformSlices();
        var a = new Buffer(6);
        var b = new Buffer(6);
        var infos = sections(2, 1);
        var first = new GpuBufferSlice[2];
        var rotated = new GpuBufferSlice[2];
        var shifted = new GpuBufferSlice[2];
        cache.write(a, 2, STRIDE, infos, first);
        cache.write(b, 2, STRIDE, infos, rotated);
        cache.write(a, 3, STRIDE, infos, shifted);
        assertSame(a, first[0].buffer());
        assertSame(b, rotated[0].buffer());
        assertSame(first[1], shifted[0]);
        assertEquals(4L * STRIDE, shifted[1].offset());
        // Previous frame's command still owns its original array and offsets.
        assertEquals(2L * STRIDE, first[0].offset());
    }

    @Test void packedBatchUsesTheSameSlotsAndBytesAsVanillaAcrossSeveralBatches() {
        var cache = new SectionUniformSlices();
        var expected = new Buffer(1030);
        var actual = new Buffer(1030);
        var batch = new SectionUniformBatch();
        for (int frame = 1; frame <= 3; frame++) {
            int count = frame == 2 ? 17 : 1024;
            var infos = sections(count, frame);
            var view = new Matrix4f().rotationY(frame);
            batch.begin(view);
            for (int i = 0; i < infos.length; i++) {
                var info = infos[i];
                infos[i] = new ChunkSectionInfo(view, info.x(), info.y(), info.z(), info.visibility(), 2048, 1024);
                batch.add(info.x(), info.y(), info.z(), info.visibility(), 2048, 1024);
            }
            var result = new GpuBufferSlice[count];
            vanilla(expected, 3, infos);
            cache.write(actual, 3, STRIDE, batch, result);
            assertEquals(expected.bytes, actual.bytes);
            for (int i = 0; i < count; i++) assertEquals((long) (i + 3) * STRIDE, result[i].offset());
        }
        assertEquals(3, actual.maps);
        assertEquals(actual.maps, actual.unmaps);
    }
}
