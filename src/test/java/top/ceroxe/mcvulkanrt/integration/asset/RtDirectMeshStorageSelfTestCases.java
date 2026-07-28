package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.MeshAsset;

import java.nio.Buffer;

/** Adversarial ownership checks for the G7 immutable direct mesh boundary. */
final class RtDirectMeshStorageSelfTestCases {
    private RtDirectMeshStorageSelfTestCases() {
    }

    static void runAll() {
        exactLayoutAndSealAreSingleOwner();
    }

    private static void exactLayoutAndSealAreSingleOwner() {
        RtDirectMeshStorage storage = new RtDirectMeshStorage(1);
        check(storage.byteCount() == 216, "one quad direct layout byte count diverged");
        check(RtDirectMeshStorage.retainedBytes(1) == 216L,
                "reservation does not match retained direct payload");
        MeshAsset mesh = storage.seal(7L);

        requireImmutableDirect(mesh.positions(), true, "positions");
        requireImmutableDirect(mesh.normals(), true, "normals");
        requireImmutableDirect(mesh.textureCoordinates(), true, "textureCoordinates");
        requireImmutableDirect(mesh.lightmapCoordinates(), true, "lightmapCoordinates");
        requireImmutableDirect(mesh.vertexColorsRgba8(), true, "vertexColorsRgba8");
        requireImmutableDirect(mesh.triangleIndices(), true, "triangleIndices");
        requireImmutableDirect(mesh.triangleMaterialIds(), true, "triangleMaterialIds");
        requireImmutableDirect(mesh.tangents(), false, "tangents");

        expectIllegalState(() -> storage.position(0, 1.0F),
                "sealed storage retained a writable position alias");
        expectIllegalState(() -> storage.seal(8L),
                "sealed storage allowed a second ownership transfer");
    }

    private static void requireImmutableDirect(Buffer buffer, boolean nonEmpty, String name) {
        check(buffer.isReadOnly(), name + " is writable");
        check(!nonEmpty || buffer.isDirect(), name + " is not direct");
    }

    private static void expectIllegalState(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
