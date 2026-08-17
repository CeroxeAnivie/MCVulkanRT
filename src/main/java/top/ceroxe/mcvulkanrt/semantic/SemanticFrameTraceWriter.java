package top.ceroxe.mcvulkanrt.semantic;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Synchronous, bounded proof writer for validated semantic submissions.
 *
 * <p>The writer never sees borrowed bytes or retains command objects. The replay
 * oracle first validates and fingerprints every command, then publishes one
 * fixed-size record here. A completed trace appears at its target path only
 * after a footer has been flushed and atomically renamed into place.</p>
 */
final class SemanticFrameTraceWriter {
    private final Path target;
    private final Path partial;
    private final long maximumBytes;
    private final DataOutputStream output;
    private long bytesWritten = SemanticFrameTraceFormat.HEADER_BYTES;
    private long submissions;
    private long commands;
    private long presentations;
    private long lastSubmitIndex = -1L;
    private long aggregateFingerprint = SemanticFrameTraceFormat.FINGERPRINT_SEED;
    private boolean completed;
    private boolean failed;

    private SemanticFrameTraceWriter(Path target, long maximumBytes) throws IOException {
        this.target = Objects.requireNonNull(target, "target").toAbsolutePath().normalize();
        if (maximumBytes < SemanticFrameTraceFormat.HEADER_BYTES
                + SemanticFrameTraceFormat.SUBMISSION_BYTES + SemanticFrameTraceFormat.TERMINAL_BYTES
                + SemanticFrameTraceFormat.FOOTER_BYTES) {
            throw new IllegalArgumentException("Semantic trace capacity is too small");
        }
        this.maximumBytes = maximumBytes;
        Path parent = this.target.getParent();
        if (parent == null) throw new IllegalArgumentException("Semantic trace path has no parent");
        Files.createDirectories(parent);
        partial = parent.resolve(this.target.getFileName().toString() + ".partial");
        if (Files.exists(this.target) || Files.exists(partial)) {
            throw new IllegalStateException("Semantic trace target already exists: " + this.target);
        }
        output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(partial,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), 64 * 1024));
        try {
            output.writeLong(SemanticFrameTraceFormat.MAGIC);
            output.writeInt(SemanticFrameTraceFormat.VERSION);
            output.writeLong(maximumBytes);
        } catch (IOException failure) {
            IOException cleanupFailure = abort();
            if (cleanupFailure != null) failure.addSuppressed(cleanupFailure);
            throw failure;
        }
    }

    static SemanticFrameTraceWriter open(Path target, long maximumBytes) {
        try {
            return new SemanticFrameTraceWriter(target, maximumBytes);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot create semantic trace: " + target, failure);
        }
    }

    void recordSubmission(long submitIndex, long commandCount, long semanticFingerprint,
            int retainedResources, int presentationCount, long presentedResource, int width, int height) {
        requireOpen();
        if (submitIndex < 0L || submitIndex <= lastSubmitIndex || commandCount <= 0L || retainedResources < 0
                || presentationCount < 0 || (presentationCount == 0
                ? presentedResource != -1L || width != 0 || height != 0
                : presentedResource <= 0L || width <= 0 || height <= 0)) {
            throw invalidate("Invalid semantic submission trace record", null);
        }
        ensureCapacity(SemanticFrameTraceFormat.SUBMISSION_BYTES + SemanticFrameTraceFormat.TERMINAL_BYTES
                + SemanticFrameTraceFormat.FOOTER_BYTES);
        final long nextCommands;
        final long nextPresentations;
        try {
            nextCommands = Math.addExact(commands, commandCount);
            nextPresentations = Math.addExact(presentations, presentationCount);
        } catch (ArithmeticException overflow) {
            throw invalidate("Semantic trace counters overflowed", overflow);
        }
        long recordFingerprint = SemanticFrameTraceFormat.submissionFingerprint(submitIndex, commandCount,
                semanticFingerprint, retainedResources, presentationCount, presentedResource, width, height);
        try {
            output.writeByte(SemanticFrameTraceFormat.SUBMISSION_RECORD);
            output.writeLong(submitIndex);
            output.writeLong(commandCount);
            output.writeLong(semanticFingerprint);
            output.writeInt(retainedResources);
            output.writeInt(presentationCount);
            output.writeLong(presentedResource);
            output.writeInt(width);
            output.writeInt(height);
        } catch (IOException failure) {
            throw invalidate("Cannot write semantic trace submission", failure);
        }
        bytesWritten += SemanticFrameTraceFormat.SUBMISSION_BYTES;
        ++submissions;
        commands = nextCommands;
        presentations = nextPresentations;
        lastSubmitIndex = submitIndex;
        aggregateFingerprint = SemanticFrameTraceFormat.mix(aggregateFingerprint, recordFingerprint);
    }

    void complete(long terminalCommandCount, long terminalSemanticFingerprint, long terminalCommandKinds,
            int invalidatedResources) {
        requireOpen();
        if (submissions == 0L || presentations == 0L || terminalCommandCount <= 0L
                || terminalCommandKinds == 0L || invalidatedResources < 0) {
            throw invalidate("Semantic trace has no completed presented submission", null);
        }
        ensureCapacity(SemanticFrameTraceFormat.TERMINAL_BYTES + SemanticFrameTraceFormat.FOOTER_BYTES);
        long terminalFingerprint = SemanticFrameTraceFormat.terminalFingerprint(
                terminalCommandCount, terminalSemanticFingerprint, terminalCommandKinds, invalidatedResources);
        aggregateFingerprint = SemanticFrameTraceFormat.mix(aggregateFingerprint, terminalFingerprint);
        try {
            output.writeByte(SemanticFrameTraceFormat.TERMINAL_RECORD);
            output.writeLong(terminalCommandCount);
            output.writeLong(terminalSemanticFingerprint);
            output.writeLong(terminalCommandKinds);
            output.writeInt(invalidatedResources);
            output.writeByte(SemanticFrameTraceFormat.FOOTER_RECORD);
            output.writeLong(submissions);
            output.writeLong(commands);
            output.writeLong(presentations);
            output.writeLong(lastSubmitIndex);
            output.writeLong(aggregateFingerprint);
            bytesWritten += SemanticFrameTraceFormat.TERMINAL_BYTES + SemanticFrameTraceFormat.FOOTER_BYTES;
            output.flush();
            output.close();
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
            completed = true;
        } catch (IOException failure) {
            throw invalidate("Cannot complete semantic trace", failure);
        }
    }

    void reject(String message) {
        requireOpen();
        throw invalidate(message, null);
    }

    private void ensureCapacity(long additionalBytes) {
        if (additionalBytes < 0L || bytesWritten > maximumBytes - additionalBytes) {
            throw invalidate("Semantic trace capacity exceeded: " + maximumBytes, null);
        }
    }

    private void requireOpen() {
        if (completed) throw new IllegalStateException("Semantic trace is already complete");
        if (failed) throw new IllegalStateException("Semantic trace is failed");
    }

    private IllegalStateException invalidate(String message, Throwable cause) {
        failed = true;
        IllegalStateException result = cause == null
                ? new IllegalStateException(message) : new IllegalStateException(message, cause);
        IOException cleanupFailure = abort();
        if (cleanupFailure != null) result.addSuppressed(cleanupFailure);
        return result;
    }

    private IOException abort() {
        IOException failure = null;
        try {
            output.close();
        } catch (IOException closeFailure) {
            failure = closeFailure;
        }
        try {
            Files.deleteIfExists(partial);
        } catch (IOException deleteFailure) {
            if (failure == null) failure = deleteFailure;
            else failure.addSuppressed(deleteFailure);
        }
        return failure;
    }
}
