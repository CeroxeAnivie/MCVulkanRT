package top.ceroxe.mcvulkanrt.semantic;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Independent structural and checksum verifier for a completed semantic proof trace. */
public final class SemanticFrameTraceVerifier {
    private SemanticFrameTraceVerifier() {
    }

    public static Result verify(Path path) {
        Path source = path.toAbsolutePath().normalize();
        final long fileBytes;
        try {
            fileBytes = Files.size(source);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot stat semantic trace: " + source, failure);
        }
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(source)))) {
            require(input.readLong() == SemanticFrameTraceFormat.MAGIC, "Semantic trace magic differs");
            require(input.readInt() == SemanticFrameTraceFormat.VERSION, "Semantic trace version differs");
            long maximumBytes = input.readLong();
            long minimumBytes = SemanticFrameTraceFormat.HEADER_BYTES + SemanticFrameTraceFormat.SUBMISSION_BYTES
                    + SemanticFrameTraceFormat.TERMINAL_BYTES + SemanticFrameTraceFormat.FOOTER_BYTES;
            require(maximumBytes >= minimumBytes, "Semantic trace declares an impossible capacity");
            require(fileBytes <= maximumBytes, "Semantic trace exceeds its declared capacity");

            long submissions = 0L;
            long commands = 0L;
            long presentations = 0L;
            long lastSubmitIndex = -1L;
            long aggregateFingerprint = SemanticFrameTraceFormat.FINGERPRINT_SEED;
            long terminalCommands = -1L;
            long terminalCommandKinds = 0L;
            int invalidatedResources = -1;
            while (true) {
                int recordType = input.read();
                require(recordType >= 0, "Semantic trace has no completion footer");
                if (recordType == SemanticFrameTraceFormat.SUBMISSION_RECORD) {
                    require(terminalCommands < 0L, "Semantic trace contains a submission after terminal cleanup");
                    long submitIndex = input.readLong();
                    long commandCount = input.readLong();
                    long semanticFingerprint = input.readLong();
                    int retainedResources = input.readInt();
                    int presentationCount = input.readInt();
                    long presentedResource = input.readLong();
                    int width = input.readInt();
                    int height = input.readInt();
                    require(submitIndex > lastSubmitIndex && commandCount > 0L && retainedResources >= 0,
                            "Semantic trace submission order or counts are invalid");
                    require(presentationCount >= 0 && (presentationCount == 0
                                    ? presentedResource == -1L && width == 0 && height == 0
                                    : presentedResource > 0L && width > 0 && height > 0),
                            "Semantic trace presentation boundary is invalid");
                    long recordFingerprint = SemanticFrameTraceFormat.submissionFingerprint(submitIndex, commandCount,
                            semanticFingerprint, retainedResources, presentationCount, presentedResource, width, height);
                    aggregateFingerprint = SemanticFrameTraceFormat.mix(aggregateFingerprint, recordFingerprint);
                    ++submissions;
                    commands = Math.addExact(commands, commandCount);
                    presentations = Math.addExact(presentations, presentationCount);
                    lastSubmitIndex = submitIndex;
                    continue;
                }
                if (recordType == SemanticFrameTraceFormat.TERMINAL_RECORD) {
                    require(terminalCommands < 0L && submissions > 0L,
                            "Semantic trace terminal cleanup order is invalid");
                    terminalCommands = input.readLong();
                    long terminalSemanticFingerprint = input.readLong();
                    terminalCommandKinds = input.readLong();
                    invalidatedResources = input.readInt();
                    require(terminalCommands > 0L && terminalCommandKinds != 0L && invalidatedResources >= 0,
                            "Semantic trace terminal cleanup is invalid");
                    long terminalFingerprint = SemanticFrameTraceFormat.terminalFingerprint(
                            terminalCommands, terminalSemanticFingerprint, terminalCommandKinds, invalidatedResources);
                    aggregateFingerprint = SemanticFrameTraceFormat.mix(aggregateFingerprint, terminalFingerprint);
                    continue;
                }
                require(recordType == SemanticFrameTraceFormat.FOOTER_RECORD,
                        "Semantic trace contains an unknown record type");
                require(terminalCommands > 0L, "Semantic trace has no terminal cleanup record");
                require(input.readLong() == submissions, "Semantic trace submission total differs");
                require(input.readLong() == commands, "Semantic trace command total differs");
                require(input.readLong() == presentations, "Semantic trace presentation total differs");
                require(input.readLong() == lastSubmitIndex, "Semantic trace final submit index differs");
                require(input.readLong() == aggregateFingerprint, "Semantic trace aggregate fingerprint differs");
                require(input.read() == -1, "Semantic trace contains data after its footer");
                require(submissions > 0L && presentations > 0L, "Semantic trace contains no presented frame");
                return new Result(submissions, commands, presentations, terminalCommands,
                        terminalCommandKinds, invalidatedResources, lastSubmitIndex, aggregateFingerprint, fileBytes);
            }
        } catch (EOFException truncated) {
            throw new IllegalStateException("Semantic trace is truncated", truncated);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read semantic trace: " + source, failure);
        }
    }

    public static void main(String[] arguments) {
        if (arguments.length != 1) throw new IllegalArgumentException("Expected one semantic trace path");
        Result result = verify(Path.of(arguments[0]));
        System.out.printf("SEMANTIC_TRACE_OK submissions=%d commands=%d presentations=%d terminalCommands=%d "
                        + "terminalKinds=%016x invalidatedResources=%d lastSubmit=%d fingerprint=%d bytes=%d%n",
                result.submissions(), result.commands(), result.presentations(), result.terminalCommands(),
                result.terminalCommandKinds(), result.invalidatedResources(), result.lastSubmitIndex(),
                result.aggregateFingerprint(), result.fileBytes());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    public record Result(long submissions, long commands, long presentations, long terminalCommands,
            long terminalCommandKinds, int invalidatedResources, long lastSubmitIndex,
            long aggregateFingerprint, long fileBytes) {
        public Result {
            if (submissions <= 0L || commands < submissions || presentations <= 0L || terminalCommands <= 0L
                    || terminalCommandKinds == 0L || invalidatedResources < 0 || lastSubmitIndex < 0L
                    || fileBytes < SemanticFrameTraceFormat.HEADER_BYTES
                    + SemanticFrameTraceFormat.SUBMISSION_BYTES + SemanticFrameTraceFormat.TERMINAL_BYTES
                    + SemanticFrameTraceFormat.FOOTER_BYTES) {
                throw new IllegalArgumentException("Invalid verified semantic trace result");
            }
        }
    }
}
