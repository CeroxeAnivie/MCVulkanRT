package top.ceroxe.mcvulkanrt.diagnostics;

public final class SmokeAutoWorldLoaderSelfTest {
    private SmokeAutoWorldLoaderSelfTest() {
    }

    public static void main(String[] args) {
        keepsDisposablePrefixOnWorldIds();
        normalizesUnsafeWorldIds();
        boundsWorldDisplayNames();
        fallsBackForInvalidSeeds();
        System.out.println("SmokeAutoWorldLoaderSelfTest passed");
    }

    private static void keepsDisposablePrefixOnWorldIds() {
        String previous = System.getProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY);
        try {
            System.setProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY, "manual");
            require(
                    SmokeAutoWorldLoader.configuredWorldId().startsWith(SmokeAutoWorldLoader.WORLD_ID_PREFIX),
                    "auto-created smoke worlds must stay identifiable for harness cleanup"
            );
        } finally {
            restoreProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY, previous);
        }
    }

    private static void normalizesUnsafeWorldIds() {
        String previous = System.getProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY);
        try {
            System.setProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY, "..\\bad/world");
            require(
                    "mcvulkanrt-smoke-bad_world".equals(SmokeAutoWorldLoader.configuredWorldId()),
                    "world id normalization must prevent path traversal"
            );
        } finally {
            restoreProperty(SmokeAutoWorldLoader.WORLD_ID_PROPERTY, previous);
        }
    }

    private static void boundsWorldDisplayNames() {
        String previous = System.getProperty(SmokeAutoWorldLoader.WORLD_NAME_PROPERTY);
        try {
            System.setProperty(SmokeAutoWorldLoader.WORLD_NAME_PROPERTY, "  A\nB\tC  ");
            require(
                    "A B C".equals(SmokeAutoWorldLoader.configuredWorldName()),
                    "world display names should be log- and UI-safe"
            );
        } finally {
            restoreProperty(SmokeAutoWorldLoader.WORLD_NAME_PROPERTY, previous);
        }
    }

    private static void fallsBackForInvalidSeeds() {
        String previous = System.getProperty(SmokeAutoWorldLoader.WORLD_SEED_PROPERTY);
        try {
            System.setProperty(SmokeAutoWorldLoader.WORLD_SEED_PROPERTY, "not-a-long");
            require(
                    SmokeAutoWorldLoader.configuredWorldSeed() == 1L,
                    "invalid smoke seeds must not crash client startup"
            );
        } finally {
            restoreProperty(SmokeAutoWorldLoader.WORLD_SEED_PROPERTY, previous);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
