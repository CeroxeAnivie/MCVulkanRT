package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.actor.RtActorStateReporter;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotReporter;
import top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticReporter;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneReporter;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentReporter;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientStateReporter;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceReloadReporter;

import java.util.concurrent.atomic.AtomicBoolean;

/** Registers only Fabric callbacks that coincide with an actual Minecraft owner boundary. */
public final class McAuthorityFabricBindings {
    private static final AtomicBoolean INSTALLED = new AtomicBoolean();

    private McAuthorityFabricBindings() {
    }

    public static void install(RtSceneApplyGateway sceneGateway) {
        install(sceneGateway, true);
    }

    public static void installObserverOnly() {
        install(null, false);
    }

    public static void installRegistryOnly() {
        installRegistryOnlyInternal();
    }

    /** Installs the G4 content owner without snapshot, asset, frame, or presentation owners. */
    public static void installContentDependencyOnly() {
        if (!INSTALLED.compareAndSet(false, true)) {
            throw new IllegalStateException("Minecraft authority Fabric bindings were installed twice");
        }
        McAuthorityObservers.activateContentDependencyOnly();
        try {
            registerAuthorityCallbacks();
            McAuthorityObserverReporter.reportInstalled();
            RtAuthorityRegistryReporter.reportInstalled();
            RtContentDependencyReporter.reportInstalled();
        } catch (Throwable registrationFailure) {
            McAuthorityObservers.markInstallationFailure();
            throw registrationFailure;
        }
    }

    /** Installs G5 live immutable capture without semantic, compiler, scene, or frame owners. */
    public static void installSnapshotOnly() {
        installSnapshotLayer(false);
    }

    /** Installs G6 classification over the exact G5 input surface, without G7+ owners. */
    public static void installSemanticOnly() {
        installSnapshotLayer(true);
    }

    /**
     * Installs the cumulative G7 host asset compiler over the live G5/G6 input surface.
     * Scene transactions, frame coordination, actor/transient owners, and presentation remain
     * deliberately absent so a G7 smoke cannot pass by borrowing a production downstream owner.
     */
    public static void installAssetCompilationOnly() {
        if (!INSTALLED.compareAndSet(false, true)) {
            throw new IllegalStateException("Minecraft authority Fabric bindings were installed twice");
        }
        RtAssetResourceReloadReporter.configure(false);
        McAuthorityObservers.activateAssetCompilationOnly();
        try {
            registerAuthorityCallbacks();
            McAuthorityObserverReporter.reportInstalled();
            RtAuthorityRegistryReporter.reportInstalled();
            RtContentDependencyReporter.reportInstalled();
            RtSnapshotReporter.reportInstalled(McAuthorityObservers.snapshotFactorySnapshot());
            RtSemanticReporter.reportG6Installed();
            RtAssetCompilerReporter.reportInstalled(McAuthorityObservers.assetPipelineSnapshot());
        } catch (Throwable registrationFailure) {
            McAuthorityObservers.markInstallationFailure();
            throw registrationFailure;
        }
    }

    private static void installSnapshotLayer(boolean installSemanticGate) {
        if (!INSTALLED.compareAndSet(false, true)) {
            throw new IllegalStateException("Minecraft authority Fabric bindings were installed twice");
        }
        RtAssetResourceReloadReporter.configure(false);
        McAuthorityObservers.activateSnapshotOnly();
        try {
            registerAuthorityCallbacks();
            McAuthorityObserverReporter.reportInstalled();
            RtAuthorityRegistryReporter.reportInstalled();
            RtContentDependencyReporter.reportInstalled();
            RtSnapshotReporter.reportInstalled(McAuthorityObservers.snapshotFactorySnapshot());
            RtSnapshotCaptureAuditReporter.reportInstalled(
                    McAuthorityObservers.snapshotCaptureAuditSnapshot()
            );
            RtAssetResourceReloadReporter.reportInstalled(RtAssetResourceCatalog.snapshot());
            if (installSemanticGate) RtSemanticReporter.reportG6Installed();
        } catch (Throwable registrationFailure) {
            McAuthorityObservers.markInstallationFailure();
            throw registrationFailure;
        }
    }

    private static void installRegistryOnlyInternal() {
        if (!INSTALLED.compareAndSet(false, true)) {
            throw new IllegalStateException("Minecraft authority Fabric bindings were installed twice");
        }
        McAuthorityObservers.activateRegistryOnly();
        try {
            registerAuthorityCallbacks();
            McAuthorityObserverReporter.reportInstalled();
            RtAuthorityRegistryReporter.reportInstalled();
        } catch (Throwable registrationFailure) {
            McAuthorityObservers.markInstallationFailure();
            throw registrationFailure;
        }
    }

    private static void install(RtSceneApplyGateway sceneGateway, boolean installDownstreamOwners) {
        if (!INSTALLED.compareAndSet(false, true)) {
            throw new IllegalStateException("Minecraft authority Fabric bindings were installed twice");
        }
        RtAssetResourceReloadReporter.configure(installDownstreamOwners);
        if (installDownstreamOwners) {
            McAuthorityObservers.activateProduction(
                    java.util.Objects.requireNonNull(sceneGateway, "sceneGateway"));
        } else {
            McAuthorityObservers.activateObserverOnly();
        }
        try {
            registerAuthorityCallbacks();
            if (installDownstreamOwners) {
                RtAuthorityRegistryReporter.reportInstalled();
                RtContentDependencyReporter.reportInstalled();
                RtSnapshotReporter.reportInstalled(McAuthorityObservers.snapshotFactorySnapshot());
                RtSemanticReporter.reportInstalled();
                RtAssetCompilerReporter.reportInstalled(McAuthorityObservers.assetPipelineSnapshot());
                RtSceneReporter.reportInstalled(McAuthorityObservers.sceneSnapshot());
                RtFrameEnvironmentReporter.reportInstalled(McAuthorityObservers.frameEnvironmentSnapshot());
                RtActorStateReporter.reportInstalled(McAuthorityObservers.actorStateSnapshot());
                RtTransientStateReporter.reportInstalled(McAuthorityObservers.transientStateSnapshot());
                RtAssetResourceReloadReporter.reportInstalled(RtAssetResourceCatalog.snapshot());
            }
        } catch (Throwable registrationFailure) {
            McAuthorityObservers.markInstallationFailure();
            throw registrationFailure;
        }
    }

    private static void registerAuthorityCallbacks() {
            // Fabric's CHUNK_LOAD fires after every successful packet application, including an
            // in-place refresh. Its current TAIL injection also fires with null when vanilla
            // rejects an out-of-range packet, which is explicitly not an applied authority fact.
            ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
                if (chunk == null || level != Minecraft.getInstance().level) return;
                ChunkPos pos = chunk.getPos();
                long chunkKey = pos.pack();
                long lightTicket = McAuthorityLightTickets.currentFullChunkTicket(chunkKey);
                emit(McAuthorityEventType.CHUNK_PACKET_APPLIED, chunkKey, 0L, lightTicket, 0L);
            });
            // Fabric covers drop, slot replacement, and view-radius shrink. Storage.onChunkRemoved
            // misses the last path, so using both sources would be incomplete and duplicate-prone.
            ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
                if (level != Minecraft.getInstance().level) return;
                emit(McAuthorityEventType.CHUNK_REMOVED, chunk.getPos().pack(), 0L, 0L, 0L);
            });
            ClientEntityEvents.ENTITY_LOAD.register((entity, level) -> {
                if (level != Minecraft.getInstance().level) return;
                emitEntity(McAuthorityEventType.ENTITY_TRACKING_STARTED, entity);
            });
            ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
                if (level != Minecraft.getInstance().level) return;
                emitEntity(McAuthorityEventType.ENTITY_TRACKING_ENDED, entity);
            });
            ClientBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, level) -> {
                if (level != Minecraft.getInstance().level) return;
                emitBlockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockEntity);
            });
            ClientBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
                if (level != Minecraft.getInstance().level) return;
                emitBlockEntity(McAuthorityEventType.BLOCK_ENTITY_REMOVED, blockEntity);
            });
            ClientTickEvents.END_CLIENT_TICK.register(client -> McAuthorityObservers.drainAtClientTick());
    }

    private static void emitEntity(McAuthorityEventType type, Entity entity) {
        long section = SectionPos.asLong(
                SectionPos.blockToSectionCoord(entity.getBlockX()),
                SectionPos.blockToSectionCoord(entity.getBlockY()),
                SectionPos.blockToSectionCoord(entity.getBlockZ())
        );
        McAuthorityObservers.emit(
                type,
                0,
                entity.getId(),
                section,
                BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()),
                entity.getUUID().getMostSignificantBits(),
                entity.getUUID().getLeastSignificantBits(),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }

    private static void emitBlockEntity(McAuthorityEventType type, BlockEntity blockEntity) {
        emit(
                type,
                blockEntity.getBlockPos().asLong(),
                BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.getType()),
                0L,
                0L
        );
    }

    private static void emit(McAuthorityEventType type, long subject, long secondary, long payload0, long payload1) {
        McAuthorityObservers.emit(
                type, 0, subject, secondary, payload0, payload1,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
