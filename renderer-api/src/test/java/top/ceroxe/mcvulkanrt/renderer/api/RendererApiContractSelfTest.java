package top.ceroxe.mcvulkanrt.renderer.api;

import java.nio.ReadOnlyBufferException;
import java.util.ArrayList;
import java.util.List;

/** Dependency-free executable contract gate for the public renderer boundary. */
public final class RendererApiContractSelfTest {
    private RendererApiContractSelfTest() {
    }

    public static void main(String[] args) {
        assertConfigurationBounds();
        assertCameraAndFrameValidation();
        assertAssetOwnership();
        assertTransactionOwnershipAndConflicts();
        assertGpuTimingIdentity();
        assertGpuFrameDescriptorValidation();
        System.out.println("RendererApiContractSelfTest passed");
    }

    private static void assertConfigurationBounds() {
        require(RendererConfiguration.defaults().maxFramesInFlight() == 3, "default frame ring changed");
        expect(IllegalArgumentException.class, () -> new RendererConfiguration(1, false, true));
        expect(IllegalArgumentException.class, () -> new RendererConfiguration(17, false, true));
    }

    private static void assertCameraAndFrameValidation() {
        CameraState camera = camera();
        RenderFrameRequest request = new RenderFrameRequest(
                7L, 3L, 1920, 1080, camera, EnvironmentState.neutral()
        );
        require(request.width() == 1920 && request.height() == 1080, "frame extent changed");
        expect(IllegalArgumentException.class, () -> new CameraState(
                0.0D, 0.0D, 0.0D,
                0.0F, 0.0F, -2.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                1.0F, 1.0F
        ));
        expect(IllegalArgumentException.class, () -> new RenderFrameRequest(
                1L, 0L, Integer.MAX_VALUE, Integer.MAX_VALUE, camera, EnvironmentState.neutral()
        ));
    }

    private static void assertAssetOwnership() {
        byte[] pixels = {1, 2, 3, 4};
        TextureAsset texture = new TextureAsset(
                1L, 1, 1,
                TextureAsset.ColorSpace.SRGB,
                TextureAsset.AddressMode.REPEAT,
                TextureAsset.AddressMode.CLAMP_TO_EDGE,
                TextureAsset.Filter.LINEAR,
                pixels
        );
        pixels[0] = 99;
        require(texture.rgba8().get(0) == 1, "texture retained caller-owned pixel array");
        expect(ReadOnlyBufferException.class, () -> texture.rgba8().put(0, (byte) 8));

        float[] positions = {0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F};
        int[] indices = {0, 1, 2};
        MeshAsset mesh = new MeshAsset(
                3L,
                positions,
                new float[0],
                new float[0],
                new float[0],
                new int[0],
                indices,
                new long[]{2L}
        );
        positions[0] = 42.0F;
        indices[0] = 2;
        require(mesh.positions().get(0) == 0.0F, "mesh retained caller-owned position array");
        require(mesh.triangleIndices().get(0) == 0, "mesh retained caller-owned index array");
        expect(ReadOnlyBufferException.class, () -> mesh.positions().put(0, 2.0F));
        expect(IllegalArgumentException.class, () -> new MeshAsset(
                4L,
                new float[]{0.0F, 0.0F, 0.0F},
                new float[0],
                new float[0],
                new float[0],
                new int[0],
                new int[]{0, 1, 0},
                new long[]{2L}
        ));
    }

    private static void assertTransactionOwnershipAndConflicts() {
        MaterialAsset material = material(2L);
        List<MaterialAsset> callerList = new ArrayList<>();
        callerList.add(material);
        long[] removals = {9L};
        SceneTransaction transaction = new SceneTransaction(
                5L,
                false,
                new SceneTransaction.Upserts(List.of(), callerList, List.of(), List.of(), List.of()),
                new SceneTransaction.Removals(
                        new long[0], removals, new long[0], new long[0], new long[0]
                )
        );
        callerList.clear();
        removals[0] = 10L;
        require(transaction.upserts().materials().size() == 1, "transaction retained caller-owned list");
        require(transaction.removals().materialIds().get(0) == 9L, "transaction retained caller-owned removal array");
        require(transaction.hasChanges(), "non-empty transaction reported no changes");
        expect(IllegalArgumentException.class, () -> new SceneTransaction(
                6L,
                false,
                new SceneTransaction.Upserts(List.of(), List.of(material), List.of(), List.of(), List.of()),
                new SceneTransaction.Removals(
                        new long[0], new long[]{2L}, new long[0], new long[0], new long[0]
                )
        ));
        expect(IllegalArgumentException.class, () -> new SceneTransaction(
                6L,
                false,
                SceneTransaction.Upserts.empty(),
                new SceneTransaction.Removals(
                        new long[]{1L, 1L}, new long[0], new long[0], new long[0], new long[0]
                )
        ));
    }

    private static void assertGpuTimingIdentity() {
        RendererDiagnostics.FrameGpuTiming timing = new RendererDiagnostics.FrameGpuTiming(
                true, 10L, 0L, 0L, 400L, 25L, 425L, 500L
        );
        require(timing.averageTotalNanos() == 425L, "GPU total timing changed");
        expect(IllegalArgumentException.class, () -> new RendererDiagnostics.FrameGpuTiming(
                true, 10L, 0L, 0L, 400L, 25L, 420L, 500L
        ));
    }

    private static void assertGpuFrameDescriptorValidation() {
        GpuFrameLease.Descriptor descriptor = new GpuFrameLease.Descriptor(
                8L,
                5L,
                1920,
                1080,
                37,
                100L,
                101L,
                8_294_400L,
                1,
                false,
                new GpuFrameLease.NativeHandle(102L, 2, GpuFrameLease.Ownership.LEASE),
                new GpuFrameLease.NativeHandle(103L, 2, GpuFrameLease.Ownership.IMPORTING_API)
        );
        require(descriptor.frameSequence() == 8L, "GPU frame descriptor changed");
        expect(IllegalArgumentException.class, () -> new GpuFrameLease.Descriptor(
                8L, 5L, 0, 1080, 37, 100L, 101L, 1L, 1, false,
                descriptor.memoryHandle(), descriptor.completionHandle()
        ));
    }

    private static CameraState camera() {
        return new CameraState(
                0.0D, 0.0D, 0.0D,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                1.0F, 0.5625F
        );
    }

    private static MaterialAsset material(long id) {
        return new MaterialAsset(
                id,
                MaterialAsset.BlendMode.MASKED,
                0xffffffff,
                -1L,
                -1L,
                -1L,
                -1L,
                0x000000ff,
                0.0F,
                0.5F,
                1.0F,
                0.0F,
                0.0F,
                1.5F,
                true
        );
    }

    private static <T extends Throwable> T expect(Class<T> type, ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return type.cast(failure);
            }
            throw new AssertionError("expected " + type.getName() + " but caught " + failure, failure);
        }
        throw new AssertionError("expected " + type.getName() + " but no exception was thrown");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Throwable;
    }
}
