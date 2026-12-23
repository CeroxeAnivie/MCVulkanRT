package top.ceroxe.mcvulkanrt.lighting;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BeaconBeamOwner;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.LiquidOptics;

/** Chunk events capture initial emission; the block mutation hook handles subsequent state changes. */
public final class ClientBlockLights {
    private static final BlockLightIndex INDEX = new BlockLightIndex();
    private static final Map<ChunkPos, LevelChunk> chunks = new HashMap<>();
    private static final Map<ChunkPos, List<BlockEntity>> beaconChunks = new HashMap<>();
    // Receiving the same column again restarts it in place, even when vanilla reuses its LevelChunk.
    private static final LinkedHashMap<ChunkPos, Scan> pending = new LinkedHashMap<>();
    private static final long SCAN_BUDGET_NANOS = 2_000_000L;
    private static final int MAX_SECTIONS_PER_TICK = 64;
    // scanPending runs on the client thread. replaceSection consumes both arrays synchronously.
    private static final byte[] scanLevels = new byte[4096];
    private static final int[] scanColors = new int[4096];
    private static final Direction[] FACES = Direction.values();
    private static ClientLevel world;
    private static final class Scan {
        final LevelChunk chunk;
        int section;
        Scan(LevelChunk chunk) { this.chunk = chunk; }
    }
    private ClientBlockLights() {}
    public static BlockLightIndex index() { return INDEX; }
    private static final long[] columnChanges=new long[256];
    private static int columnSlot(int x,int z){return (x&15)+16*(z&15);}
    public static long columnRevision(int x,int z){return columnChanges[columnSlot(x,z)];}
    public static int pendingChunks() { return pending.size(); }
    public static void captureBeams(DynamicLightBuffer buffer, BlockLightIndex.SectionRange range) {
        if(range==null) return;
        for(var chunk:beaconChunks.values()) for(var entity:chunk) {
            if(!(entity instanceof BeaconBeamOwner owner)) continue;
            var pos=entity.getBlockPos();
            if(pos.getX()/16.0<range.minX()-1 || pos.getX()/16.0>range.maxX()+1
                    || pos.getZ()/16.0<range.minZ()-1 || pos.getZ()/16.0>range.maxZ()+1) continue;
            var sections=owner.getBeamSections();
            int bottom=pos.getY();
            for(int i=0;i<sections.size();i++) {
                var section=sections.get(i);
                int top=bottom+(i==sections.size()-1 ? 2048 : section.getHeight());
                // Sample long self-lit volumes, clipped to receiver bounds rather than a light-count cap.
                int low=Math.max(bottom,range.minY()*16), high=Math.min(top,(range.maxY()+1)*16);
                for(int y=low;y<high;y+=2) buffer.addKeyedObservation(entity,y,pos.getX()+.5,y+.5,pos.getZ()+.5,15,section.getColor(),.25f);
                bottom=top;
            }
        }
    }

    public static void register() {
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            top.ceroxe.mcvulkanrt.bridge.WorldBounceField.invalidateColumn(level,chunk.getPos().x(),chunk.getPos().z());
            if (level != world) { reset(); world = level; }
            chunks.put(chunk.getPos(), chunk);
            columnChanges[columnSlot(chunk.getPos().x(),chunk.getPos().z())]++;
            refreshBeacons(chunk);
            INDEX.removeChunk(chunk.getPos().x(), chunk.getPos().z(), chunk.getMinSectionY(), chunk.getSections().length);
            pending.put(chunk.getPos(), new Scan(chunk));
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            if (level == world && chunks.remove(chunk.getPos(), chunk)) retireColumn(level,chunk);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientTickEvents.END_CLIENT_TICK.register(client -> scanPending());
    }

    /** Forget packets can arrive after the column has left the vanilla cache's coordinate window. */
    public static void forgetColumn(ClientLevel level, ChunkPos position) {
        if (level != world) return;
        var chunk = chunks.remove(position);
        if (chunk != null) retireColumn(level,chunk);
    }

    private static void retireColumn(ClientLevel level, LevelChunk chunk) {
        var pos = chunk.getPos();
        pending.remove(pos);
        columnChanges[columnSlot(pos.x(),pos.z())]++;
        top.ceroxe.mcvulkanrt.bridge.WorldBounceField.invalidateColumn(level,pos.x(),pos.z());
        beaconChunks.remove(pos);
        INDEX.removeChunk(pos.x(),pos.z(),chunk.getMinSectionY(),chunk.getSections().length);
    }

    public static void refreshAfterBlockChange(ClientLevel level, BlockPos position) {
        if (level != world) return;
        columnChanges[columnSlot(position.getX()>>4,position.getZ()>>4)]++;
        var chunk = chunks.get(new ChunkPos(position.getX() >> 4, position.getZ() >> 4));
        if (chunk != null) refreshBeacons(chunk);
        var neighbor = new BlockPos.MutableBlockPos();
        refreshEmission(position, neighbor);
        // Exposing or sealing one face also changes the adjacent medium sources.
        for (var direction : FACES) refreshEmission(position.relative(direction), neighbor);
    }

    private static void refreshBeacons(LevelChunk chunk) {
        var owners = new ArrayList<BlockEntity>();
        for (var entity : chunk.getBlockEntities().values()) {
            if (entity instanceof BeaconBeamOwner) owners.add(entity);
        }
        if (owners.isEmpty()) beaconChunks.remove(chunk.getPos());
        else beaconChunks.put(chunk.getPos(), List.copyOf(owners));
    }

    private static void refreshEmission(BlockPos position, BlockPos.MutableBlockPos neighbor) {
        if (!world.getChunkSource().hasChunk(position.getX() >> 4, position.getZ() >> 4)) return;
        var state = world.getBlockState(position);
        var emission = EmissionMaterials.block(state);
        int level = emission.level() > 0 && buriedMedium(position, state, neighbor) ? 0 : emission.level();
        INDEX.set(position.getX(), position.getY(), position.getZ(), level, sourceColor(position,state,emission.rgb()));
    }

    private static int sourceColor(BlockPos position,BlockState state,int rgb) {
        int support = state.getBlock() instanceof net.minecraft.world.level.block.BaseTorchBlock ? BlockLightIndex.TORCH_SUPPORT
                : state.is(Blocks.LAVA) ? BlockLightIndex.LAVA_PATCH : state.isSolidRender() ? BlockLightIndex.SOLID_EMITTER : 0;
        if(state.is(Blocks.LANTERN) && state.getValue(LanternBlock.HANGING) && !state.getValue(LanternBlock.WATERLOGGED))
            support=BlockLightIndex.HANGING_LANTERN;
        if(state.is(Blocks.TORCH)){
            var post=world.getBlockState(position.below());
            if(post.getBlock() instanceof FenceBlock && !post.getValue(FenceBlock.WATERLOGGED)
                    && !post.getValue(FenceBlock.NORTH) && !post.getValue(FenceBlock.SOUTH)
                    && !post.getValue(FenceBlock.EAST) && !post.getValue(FenceBlock.WEST))support|=BlockLightIndex.POST_TORCH;
        }
        return (rgb & 0xffffff) | support;
    }

    /** A sealed opaque emitting medium has no externally visible emitter support. */
    private static boolean buriedMedium(BlockPos position, BlockState state, BlockPos.MutableBlockPos neighborPos) {
        if (Boolean.getBoolean("mcvulkanrt.keepBuriedMediumLights")) return false;
        var fluid = state.getFluidState();
        var profile = LiquidOptics.profile(fluid);
        if (profile == null || !profile.emissive()) return false;
        for (var direction : FACES) {
            neighborPos.setWithOffset(position, direction);
            if (!world.getChunkSource().hasChunk(neighborPos.getX() >> 4, neighborPos.getZ() >> 4)) return false;
            var neighbor = world.getBlockState(neighborPos);
            var neighborFluid = neighbor.getFluidState();
            if (!neighborFluid.isEmpty() && neighborFluid.getType().isSame(fluid.getType())) continue;
            if (neighbor.isSolidRender()) continue;
            return false;
        }
        return true;
    }
    private static void scanPending() {
        if(world==null) return;
        if (EmissionMaterials.pollReload()) {
            pending.clear();
            for (var chunk : chunks.values()) pending.put(chunk.getPos(), new Scan(chunk));
        }
        if (pending.isEmpty()) return;
        try (var phase = RenderPhaseEvent.start("light-capture")) {
            long deadline = System.nanoTime() + SCAN_BUDGET_NANOS;
            int scanned = 0;
            var position=new BlockPos.MutableBlockPos();
            var neighbor=new BlockPos.MutableBlockPos();
            var jobs = pending.values().iterator();
            var job = jobs.next();
            do {
                var section = job.chunk.getSection(job.section);
                byte[] levels = null;
                int[] colors = null;
                if (section.maybeHas(state -> EmissionMaterials.block(state).level() != 0)) {
                    levels = scanLevels;
                    colors = scanColors;
                    int ox=job.chunk.getPos().x()*16, oy=world.getMinY()+job.section*16, oz=job.chunk.getPos().z()*16;
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        var state=section.getBlockState(x,y,z);var emission=EmissionMaterials.block(state);
                        int local=x | y<<4 | z<<8;
                        int level=emission.level();
                        if(level!=0){
                            position.set(ox+x,oy+y,oz+z);
                            if(buriedMedium(position,state,neighbor))level=0;
                            else colors[local]=sourceColor(position,state,emission.rgb());
                        }
                        // All levels are overwritten; colors are read only for nonzero levels.
                        levels[local]=(byte)level;
                    }
                }
                INDEX.replaceSection(job.chunk.getPos().x(), job.chunk.getSectionYFromSectionIndex(job.section), job.chunk.getPos().z(), levels,colors);
                if (++job.section == job.chunk.getSections().length) {
                    jobs.remove();
                    if (!jobs.hasNext()) break;
                    job = jobs.next();
                }
            } while (++scanned < MAX_SECTIONS_PER_TICK && System.nanoTime() < deadline);
        }
    }

    public static void reset() { world = null; chunks.clear(); beaconChunks.clear(); pending.clear(); INDEX.clear(); }
}
