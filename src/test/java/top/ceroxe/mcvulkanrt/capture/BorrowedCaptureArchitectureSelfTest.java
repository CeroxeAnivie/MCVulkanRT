package top.ceroxe.mcvulkanrt.capture;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.Executor;

public final class BorrowedCaptureArchitectureSelfTest {
    private BorrowedCaptureArchitectureSelfTest() {
    }

    public static void main(String[] args) {
        verifyRuntimeCannotRetainSubmissionPayloads();
        verifyObserverContractIsSynchronousByConstruction();
        verifyZeroCopySnapshotContract();
        System.out.println("BORROWED_CAPTURE_ARCHITECTURE_OK surfaces=" + CaptureSurface.values().length);
    }

    private static void verifyRuntimeCannotRetainSubmissionPayloads() {
        for (Field field : BorrowedCaptureRuntime.class.getDeclaredFields()) {
            Class<?> type = field.getType();
            require(!Buffer.class.isAssignableFrom(type), "runtime retains a Buffer field: " + field);
            require(!Collection.class.isAssignableFrom(type), "runtime retains a Collection field: " + field);
            require(!Map.class.isAssignableFrom(type), "runtime retains a Map field: " + field);
            require(!Executor.class.isAssignableFrom(type), "runtime owns an Executor field: " + field);
        }
    }

    private static void verifyObserverContractIsSynchronousByConstruction() {
        for (Method method : BorrowedSubmissionObserver.class.getDeclaredMethods()) {
            require(method.getReturnType() == void.class, "observer method can return deferred state: " + method);
            require(!Modifier.isStatic(method.getModifiers()), "observer method unexpectedly static: " + method);
        }
    }

    private static void verifyZeroCopySnapshotContract() {
        BorrowedCaptureRuntime.Snapshot snapshot = new BorrowedCaptureRuntime.Snapshot(1L, 1L, 1L, 1L,
                0L, 0L, 0L, 0L, 0L);
        require(snapshot.structurallyValid(), "zero-copy snapshot should be valid");
        require(!new BorrowedCaptureRuntime.Snapshot(1L, 1L, 1L, 1L, 0L, 1L, 0L, 0L, 0L)
                .structurallyValid(), "copied borrowed bytes must fail validation");
        require(!new BorrowedCaptureRuntime.Snapshot(1L, 1L, 1L, 1L, 0L, 0L, 0L, 1L, 0L)
                .structurallyValid(), "deferred borrowing must fail validation");
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
