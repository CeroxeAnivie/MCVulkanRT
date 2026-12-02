package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread staging for one synchronous MC 26.2 chunk-uniform upload. */
public final class SectionUniformBatch {
    public static final ChunkSectionInfo[] NO_INFOS = new ChunkSectionInfo[0];
    public static final Matrix4f VIEW_MARKER = new Matrix4f();
    // Mixin checks constructor redirects for null before the redirected List.add discards the result.
    // This marker is never uploaded; the real section values live in inputs.
    public static final ChunkSectionInfo STAGED_INFO = new ChunkSectionInfo(VIEW_MARKER, 0, 0, 0, 0, 0, 0);
    private static final int SIZE = DynamicUniforms.CHUNK_SECTION_UBO_SIZE;
    // ChunkSectionInfo.write: mat4, float, ivec2, ivec3. Leave both std140 padding gaps untouched.
    private static final int VISIBILITY = 64, ATLAS = 72, ORIGIN = 80;
    private static final int ROW_WORDS = 4;
    private final ByteBuffer viewBytes = ByteBuffer.allocateDirect(VISIBILITY).order(ByteOrder.nativeOrder());
    private int[] sections = new int[0];
    private int count, atlasWidth, atlasHeight;

    public interface Access {
        DynamicUniformStorage<ChunkSectionInfo> mcvulkanrt$chunkSections();
    }

    public interface Writer {
        GpuBufferSlice[] mcvulkanrt$writeSections(SectionUniformBatch batch);
    }

    public void begin(Matrix4fc view) {
        view.get(0, viewBytes);
        count = 0;
    }
    public int size() { return count; }

    /** The atlas extent and view are shared by every admitted section of this call to prepareChunkRenders. */
    public void add(int x, int y, int z, float visibility, int width, int height) {
        if (count == 0) {
            atlasWidth = width;
            atlasHeight = height;
        }
        int offset = count * ROW_WORDS;
        if (offset == sections.length) sections = Arrays.copyOf(sections, Math.max(16 * ROW_WORDS, offset * 2));
        sections[offset] = x;
        sections[offset + 1] = y;
        sections[offset + 2] = z;
        sections[offset + 3] = Float.floatToRawIntBits(visibility);
        count++;
    }

    public void write(int index, ByteBuffer destination) {
        int source = index * ROW_WORDS, target = destination.position();
        destination.put(target, viewBytes, 0, VISIBILITY);
        destination.putInt(target + VISIBILITY, sections[source + 3]);
        destination.putInt(target + ATLAS, atlasWidth).putInt(target + ATLAS + 4, atlasHeight);
        destination.putInt(target + ORIGIN, sections[source]).putInt(target + ORIGIN + 4, sections[source + 1])
                .putInt(target + ORIGIN + 8, sections[source + 2]);
        destination.position(target + SIZE);
    }

    /** Storage retains only the last uniform for writeUniform deduplication; it must own its matrix. */
    public ChunkSectionInfo lastUniform() {
        int offset = (count - 1) * ROW_WORDS;
        return new ChunkSectionInfo(new Matrix4f().set(0, viewBytes), sections[offset], sections[offset + 1],
                sections[offset + 2], Float.intBitsToFloat(sections[offset + 3]), atlasWidth, atlasHeight);
    }
}
