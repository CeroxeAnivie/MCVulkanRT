package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtBlockEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureTarget;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotSource;

/** Deterministic mutable live-object analogue; emitted snapshots must not retain this state. */
final class RtSnapshotTestSource implements RtSnapshotSource {
    int revision;
    int sectionCaptures;
    boolean omitLastVoxel;
    boolean duplicateFirstVoxel;
    boolean maximumBlockEntities;
    boolean invalidModelTint;
    RuntimeException sectionFailure;
    Error sectionError;
    Error actorError;
    Runnable afterSectionCopy;
    RtEntitySnapshotData entityData;
    RtBlockEntitySnapshotData blockEntityData;

    @Override
    public void captureSection(
            long sectionKey,
            top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration assetResources,
            RtSectionCaptureTarget target
    ) {
        sectionCaptures++;
        if (sectionError != null) throw sectionError;
        if (sectionFailure != null) throw sectionFailure;
        for (int z = -2; z <= 17; z++) {
            for (int y = -2; y <= 17; y++) {
                for (int x = -2; x <= 17; x++) {
                    target.aoOcclusion(x, y, z, true);
                    if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) continue;
                    if (omitLastVoxel && x == 16 && y == 16 && z == 16) continue;
                    int state = Math.floorMod(x * 31 + y * 17 + z * 13 + revision, 4096);
                    int fluid = Math.floorMod(x * 7 + y * 5 + z * 3 + revision, 64);
                    int blockLight = Math.floorMod(x + y + z + revision, 16);
                    int skyLight = Math.floorMod(x * 3 + y + z * 5 + revision, 16);
                    target.voxel(x, y, z, state, fluid, blockLight << 4 | skyLight << 20,
                            1.0f, false);
                    if (x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16) {
                        target.fluidSurface(x, y, z, 0xffffff, 0.0f, 0.0f);
                    }
                    if (x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16) {
                        long seed = mix(sectionKey, x, y, z, revision);
                        target.centerVoxel(x, y, z, seed);
                        int tintCount = invalidModelTint ? 1 : 0;
                        int tint = invalidModelTint ? 0xff12_3456 : 0;
                        target.modelTints(x, y, z, tintCount, tint, 0, 0, 0);
                    }
                }
            }
        }
        target.sectionShading(true, 0.5f, 1.0f, 0.8f, 0.8f, 0.6f, 0.6f);
        if (duplicateFirstVoxel) target.voxel(-1, -1, -1, 0, 0, 0, 1.0f, false);
        int sectionX = SectionPos.x(sectionKey);
        int sectionY = SectionPos.y(sectionKey);
        int sectionZ = SectionPos.z(sectionKey);
        if (maximumBlockEntities) {
            for (int z = 15; z >= 0; z--) {
                for (int y = 15; y >= 0; y--) {
                    for (int x = 15; x >= 0; x--) {
                        target.blockEntity(new BlockPos(
                                sectionX * 16 + x,
                                sectionY * 16 + y,
                                sectionZ * 16 + z
                        ).asLong());
                    }
                }
            }
        } else {
            target.blockEntity(new BlockPos(sectionX * 16 + 15, sectionY * 16 + 1, sectionZ * 16 + 2).asLong());
            target.blockEntity(new BlockPos(sectionX * 16, sectionY * 16, sectionZ * 16).asLong());
        }
        Runnable callback = afterSectionCopy;
        afterSectionCopy = null;
        if (callback != null) callback.run();
    }

    @Override
    public RtEntitySnapshotData captureEntity(int entityId) {
        if (actorError != null) throw actorError;
        return entityData;
    }

    @Override
    public RtBlockEntitySnapshotData captureBlockEntity(long blockPos) {
        return blockEntityData;
    }

    private static long mix(long sectionKey, int x, int y, int z, int revision) {
        long value = sectionKey ^ Integer.toUnsignedLong(revision) * 0x9E37_79B9L;
        value ^= (long) x * 0xBF58_476D_1CE4_E5B9L;
        value ^= (long) y * 0x94D0_49BB_1331_11EBL;
        value ^= (long) z * 0xD6E8_FEB8_6659_FD93L;
        value ^= value >>> 30;
        value *= 0xBF58_476D_1CE4_E5B9L;
        value ^= value >>> 27;
        return value;
    }
}
