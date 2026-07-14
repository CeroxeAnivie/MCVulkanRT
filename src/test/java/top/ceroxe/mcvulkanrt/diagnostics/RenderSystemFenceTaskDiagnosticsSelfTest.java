package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RenderSystemFenceTaskDiagnosticsSelfTest {
    private RenderSystemFenceTaskDiagnosticsSelfTest() {
    }

    public static void main(String[] arguments) {
        String previous = System.getProperty(RenderSystemFenceTaskDiagnostics.ENABLED_PROPERTY);
        try {
            System.setProperty(RenderSystemFenceTaskDiagnostics.ENABLED_PROPERTY, "true");
            RenderSystemFenceTaskDiagnostics.resetForTest();

            Runnable first = new NamedRunnable();
            Runnable second = () -> { };
            RenderSystemFenceTaskDiagnostics.taskQueued(first);
            RenderSystemFenceTaskDiagnostics.taskQueued(second);
            assertEquals(
                    List.of(first.getClass().getName(), second.getClass().getName()),
                    RenderSystemFenceTaskDiagnostics.pendingTasksForTest(),
                    "enqueue order"
            );

            assertFalse(
                    RenderSystemFenceTaskDiagnostics.awaitFence(() -> false),
                    "an incomplete fence must preserve its result"
            );
            assertEquals(2, RenderSystemFenceTaskDiagnostics.pendingTasksForTest().size(), "poll must not dequeue");

            AtomicBoolean ran = new AtomicBoolean();
            RenderSystemFenceTaskDiagnostics.beginDrain();
            RenderSystemFenceTaskDiagnostics.runCallback(() -> ran.set(true));
            RenderSystemFenceTaskDiagnostics.endDrain();
            assertTrue(ran.get(), "callback must run");
            assertEquals(1, RenderSystemFenceTaskDiagnostics.pendingTasksForTest().size(), "callback dequeues one task");

            IllegalStateException expected = new IllegalStateException("expected");
            try {
                RenderSystemFenceTaskDiagnostics.runCallback(() -> {
                    throw expected;
                });
                throw new AssertionError("callback exception was swallowed");
            } catch (IllegalStateException actual) {
                assertTrue(actual == expected, "callback exception identity must be preserved");
            }
            assertEquals(1, RenderSystemFenceTaskDiagnostics.pendingTasksForTest().size(), "failed callback remains queued");

            System.out.println("RenderSystemFenceTaskDiagnosticsSelfTest passed");
        } finally {
            RenderSystemFenceTaskDiagnostics.resetForTest();
            if (previous == null) {
                System.clearProperty(RenderSystemFenceTaskDiagnostics.ENABLED_PROPERTY);
            } else {
                System.setProperty(RenderSystemFenceTaskDiagnostics.ENABLED_PROPERTY, previous);
            }
        }
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertTrue(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
    }

    private static void assertFalse(boolean value, String message) {
        assertTrue(!value, message);
    }

    private static final class NamedRunnable implements Runnable {
        @Override
        public void run() {
        }
    }
}
