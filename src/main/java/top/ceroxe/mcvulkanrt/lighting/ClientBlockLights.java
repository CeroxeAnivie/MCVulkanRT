package top.ceroxe.mcvulkanrt.lighting;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;

/** Chunk events capture initial emission; the block mutation hook handles subsequent state changes. */
public final class ClientBlockLights {
    private static final BlockLightIndex INDEX = new BlockLightIndex();
    private static final Map<ChunkPos, LevelChunk> chunks = new HashMap<>();
    private static final ArrayDeque<Scan> pending = new ArrayDeque<>();
    private static ClientLevel world;
    private static final class Scan {
        final LevelChunk chunk;
        int section;
        Scan(LevelChunk chunk) { this.chunk = chunk; }
    }
    private ClientBlockLights() {}
    public static BlockLightIndex index() { return INDEX; }
    public static int pendingChunks() { return pending.size(); }

    public static void register() {
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            if (level != world) { reset(); world = level; }
            chunks.put(chunk.getPos(), chunk);
            INDEX.removeChunk(chunk.getPos().x(), chunk.getPos().z());
            pending.addLast(new Scan(chunk));
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            if (level != world || !chunks.remove(chunk.getPos(), chunk)) return;
            INDEX.removeChunk(chunk.getPos().x(), chunk.getPos().z());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientTickEvents.END_CLIENT_TICK.register(client -> scanPending());
    }

    public static void changed(ClientLevel level, BlockPos position, int emission) {
        if (level == world) INDEX.set(position.getX(), position.getY(), position.getZ(), emission);
    }

    private static void scanPending() {
        if (pending.isEmpty()) return;
        try (var phase = new RenderPhaseEvent("light-capture")) {
            long deadline = System.nanoTime() + 2_000_000L;
            int scanned = 0;
            do {
                var job = pending.peekFirst();
                if (chunks.get(job.chunk.getPos()) != job.chunk) { pending.removeFirst(); continue; }
                var section = job.chunk.getSection(job.section);
                byte[] levels = null;
                if (section.maybeHas(state -> state.getLightEmission() != 0)) {
                    levels = new byte[4096];
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        levels[x | y << 4 | z << 8] = (byte)section.getBlockState(x, y, z).getLightEmission();
                    }
                }
                INDEX.replaceSection(job.chunk.getPos().x(), job.chunk.getSectionYFromSectionIndex(job.section), job.chunk.getPos().z(), levels);
                if (++job.section == job.chunk.getSections().length) pending.removeFirst();
            } while (!pending.isEmpty() && ++scanned < 64 && System.nanoTime() < deadline);
        }
    }

    public static void reset() { world = null; chunks.clear(); pending.clear(); INDEX.clear(); }
}
