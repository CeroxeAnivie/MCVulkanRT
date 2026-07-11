package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.BlockPos;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

public final class VanillaBlockEntityRenderStateAdapterSelfTest {
    private VanillaBlockEntityRenderStateAdapterSelfTest() {
    }

    public static void main(String[] args) {
        preservesBlockPositionLightAndStableIdentity();
        distinguishesBlockEntityTypesAtSamePosition();
        sustainsMcLikeBlockEntityChurnAboveThousandFps();
        System.out.println("VanillaBlockEntityRenderStateAdapterSelfTest passed");
    }

    private static void preservesBlockPositionLightAndStableIdentity() {
        BlockPos position = new BlockPos(12, 64, -9);
        int lightCoords = 0x00B00070;
        DynamicRenderScene.DynamicPrimitive first = VanillaBlockEntityRenderStateAdapter.primitive(
                position, "ChestRenderState", lightCoords, false);
        DynamicRenderScene.DynamicPrimitive second = VanillaBlockEntityRenderStateAdapter.primitive(
                position, "ChestRenderState", lightCoords, false);

        require(first.id() == second.id(), "same block entity state must preserve stable primitive identity");
        require(first.kind() == DynamicRenderScene.PrimitiveKind.BLOCK_ENTITY, "block entity kind mismatch");
        requireNear((float) first.x(), 12.5F, "block entity center x mismatch");
        requireNear((float) first.y(), 64.5F, "block entity center y mismatch");
        requireNear((float) first.z(), -8.5F, "block entity center z mismatch");
        require(first.packedLight() == lightCoords, "block entity packed light mismatch");
    }

    private static void distinguishesBlockEntityTypesAtSamePosition() {
        BlockPos position = new BlockPos(3, 70, 4);
        long chest = VanillaBlockEntityRenderStateAdapter.primitiveId(position, "ChestRenderState");
        long sign = VanillaBlockEntityRenderStateAdapter.primitiveId(position, "SignRenderState");
        require(chest != sign, "different block entity render-state types must not alias at one position");
        int normal = VanillaBlockEntityRenderStateAdapter.stableRgba("ChestRenderState", false);
        int breaking = VanillaBlockEntityRenderStateAdapter.stableRgba("ChestRenderState", true);
        require(normal != breaking, "breaking overlay state must remain visible in RT material policy");
    }

    private static void sustainsMcLikeBlockEntityChurnAboveThousandFps() {
        final int frames = 4096;
        final int blockEntitiesPerFrame = 256;
        BlockPos[] positions = new BlockPos[blockEntitiesPerFrame];
        int[] lights = new int[blockEntitiesPerFrame];
        for (int index = 0; index < positions.length; index++) {
            positions[index] = new BlockPos(index & 31, 60 + ((index >>> 5) & 7), index >>> 8);
            lights[index] = 0x00F000F0 - (index & 15) * 0x00010001;
        }

        long startNanos = System.nanoTime();
        long checksum = 0L;
        for (int frame = 0; frame < frames; frame++) {
            for (int index = 0; index < positions.length; index++) {
                if ((frame & 31) == 0 && (index & 15) == 0) {
                    positions[index] = positions[index].offset(0, 0, 1);
                }
                DynamicRenderScene.DynamicPrimitive primitive = VanillaBlockEntityRenderStateAdapter.primitive(
                        positions[index], "StressBlockEntity", lights[index], false);
                checksum = checksum * 31L + primitive.id();
                checksum = checksum * 31L + primitive.packedLight();
            }
        }
        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        long framesPerSecond = frames * 1_000_000_000L / elapsedNanos;
        require(checksum != 0L, "block entity stress checksum must observe extracted facts");
        require(framesPerSecond >= 1000L,
                "MC-like block entity extraction stress gate below 1000 FPS: fps=" + framesPerSecond
                        + ", frames=" + frames
                        + ", blockEntitiesPerFrame=" + blockEntitiesPerFrame);
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
