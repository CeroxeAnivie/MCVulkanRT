package top.ceroxe.mcvulkanrt.diagnostics;

public final class SmokeScreenshotCaptureSelfTest {
    private SmokeScreenshotCaptureSelfTest() {
    }

    public static void main(String[] args) {
        sanitizesSmokeScreenshotFilename();
        appendsPngExtensionForHarnessArtifacts();
        System.out.println("SmokeScreenshotCaptureSelfTest passed");
    }

    private static void sanitizesSmokeScreenshotFilename() {
        String previous = System.getProperty(SmokeScreenshotCapture.FILENAME_PROPERTY);
        try {
            System.setProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, "..\\bad/name");
            require(
                    ".._bad_name.png".equals(SmokeScreenshotCapture.screenshotFilename()),
                    "smoke screenshot filename must stay inside Minecraft's screenshots directory"
            );
        } finally {
            restoreProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, previous);
        }
    }

    private static void appendsPngExtensionForHarnessArtifacts() {
        String previous = System.getProperty(SmokeScreenshotCapture.FILENAME_PROPERTY);
        try {
            System.setProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, "mcvulkanrt-smoke");
            require(
                    "mcvulkanrt-smoke.png".equals(SmokeScreenshotCapture.screenshotFilename()),
                    "smoke screenshot filename must be a PNG artifact"
            );
        } finally {
            restoreProperty(SmokeScreenshotCapture.FILENAME_PROPERTY, previous);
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
