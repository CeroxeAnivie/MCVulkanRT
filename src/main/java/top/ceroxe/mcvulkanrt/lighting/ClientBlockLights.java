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
    public static java.util.List<top.ceroxe.rt.renderer.api.SparseLightSource> sparseSources(BlockLightIndex.SectionRange range,long now) {
        if(world==null)return java.util.List.of();
        // Legacy direct lighting measures support from the whole emitting voxel,
        // including thin torches and empty-shape fire, rather than collision shape.
        return INDEX.sparseSources(range,now,(x,y,z)->EMITTING_VOXEL);
    }
    private static final net.minecraft.world.phys.AABB EMITTING_VOXEL = new net.minecraft.world.phys.AABB(0,0,0,1,1,1);
    public static java.util.List<top.ceroxe.rt.renderer.api.SceneLight> sceneLights(BlockLightIndex.SectionRange range, long now) {
        if (world == null) return java.util.List.of();
        return INDEX.sceneLights(range, now, (x,y,z) -> {
            var pos = new BlockPos(x,y,z);
            var state = world.getBlockState(pos);
            var shape = state.getShape(world,pos);
            if (shape.isEmpty() && !state.getFluidState().isEmpty()) shape = state.getFluidState().getShape(world,pos);
            // Empty-shape emitters (e.g. fire) occupy an emitting voxel rather than a hidden center point.
            return shape.isEmpty() ? new net.minecraft.world.phys.AABB(0,0,0,1,1,1) : shape.bounds();
        });
    }
    public static void captureBeams(DynamicLightBuffer buffer, BlockLightIndex.SectionRange range) {
        if(range==null) return;
        for(var chunk:chunks.values()) for(var entity:chunk.getBlockEntities().values()) {
            var pos=entity.getBlockPos();
            if(pos.getX()/16.0<range.minX()-1 || pos.getX()/16.0>range.maxX()+1
                    || pos.getZ()/16.0<range.minZ()-1 || pos.getZ()/16.0>range.maxZ()+1) continue;
            if(entity instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign) SignLights.capture(sign,buffer);
            if(!(entity instanceof net.minecraft.world.level.block.entity.BeaconBeamOwner owner)) continue;
            var sections=owner.getBeamSections();
            int bottom=pos.getY();
            for(int i=0;i<sections.size();i++) {
                var section=sections.get(i);
                int top=bottom+(i==sections.size()-1 ? 2048 : section.getHeight());
                // Sample long self-lit volumes, clipped to receiver bounds rather than a light-count cap.
                int low=Math.max(bottom,range.minY()*16), high=Math.min(top,(range.maxY()+1)*16);
                for(int y=low;y<high;y+=2) buffer.addObserved(entity,pos.getX()+.5,y+.5,pos.getZ()+.5,15,section.getColor(),.25f);
                bottom=top;
            }
        }
    }

    public static void register() {
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            if (level != world) { reset(); world = level; }
            chunks.put(chunk.getPos(), chunk);
            INDEX.removeChunk(chunk.getPos().x(), chunk.getPos().z());
            INDEX.neighboringChunkChanged(chunk.getPos().x(), chunk.getPos().z());
            pending.addLast(new Scan(chunk));
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            if (level != world || !chunks.remove(chunk.getPos(), chunk)) return;
            INDEX.removeChunk(chunk.getPos().x(), chunk.getPos().z());
            INDEX.neighboringChunkChanged(chunk.getPos().x(), chunk.getPos().z());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Disconnect callbacks can precede the final old-world render or packet.
            if(world!=client.level){reset();world=client.level;}
            scanPending();
        });
    }

    public static void changed(ClientLevel level, BlockPos position, net.minecraft.world.level.block.state.BlockState state) {
        if (level == world) {
            INDEX.shapeChanged(position.getX(), position.getY(), position.getZ());
            var emission = EmissionMaterials.block(state);
            INDEX.setSmooth(position.getX(), position.getY(), position.getZ(), emission.level(), emission.rgb(), System.nanoTime());
        }
    }

    private static void scanPending() {
        if(world==null) return;
        if (EmissionMaterials.pollReload()) {
            INDEX.clear(); pending.clear();
            for (var chunk : chunks.values()) pending.addLast(new Scan(chunk));
        }
        if (pending.isEmpty()) return;
        try (var phase = new RenderPhaseEvent("light-capture")) {
            long deadline = System.nanoTime() + 2_000_000L;
            int scanned = 0;
            do {
                var job = pending.peekFirst();
                if (chunks.get(job.chunk.getPos()) != job.chunk) { pending.removeFirst(); continue; }
                var section = job.chunk.getSection(job.section);
                byte[] levels = null;
                int[] colors = null;
                if (section.maybeHas(state -> EmissionMaterials.block(state).level() != 0)) {
                    levels = new byte[4096];
                    colors = new int[4096];
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        var emission=EmissionMaterials.block(section.getBlockState(x,y,z));
                        int local=x | y<<4 | z<<8;
                        levels[local]=(byte)emission.level(); colors[local]=emission.rgb();
                    }
                }
                INDEX.replaceSection(job.chunk.getPos().x(), job.chunk.getSectionYFromSectionIndex(job.section), job.chunk.getPos().z(), levels,colors);
                if (++job.section == job.chunk.getSections().length) pending.removeFirst();
            } while (!pending.isEmpty() && ++scanned < 64 && System.nanoTime() < deadline);
        }
    }

    public static void reset() { world = null; chunks.clear(); pending.clear(); INDEX.clear(); }
}
