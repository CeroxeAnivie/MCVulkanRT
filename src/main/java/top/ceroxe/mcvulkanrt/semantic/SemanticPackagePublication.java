package top.ceroxe.mcvulkanrt.semantic;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Versioned, portable attestation for one published G2 package.
 *
 * <p>The runtime package deliberately remains an in-process immutable object because its owned
 * assets are native byte ranges.  This file is the release/consumer contract: it records the
 * package schema, identity, digest, ownership accounting, and independent oracle result.  A clean
 * consumer can verify that a package it received corresponds exactly to the published attestation
 * before allowing any projection or execution.</p>
 */
public final class SemanticPackagePublication {
    private static final int MAGIC = 0x4D435047; // MCPG
    private static final int FORMAT_VERSION = 2;

    private SemanticPackagePublication() {
    }

    public static Manifest publish(Path destination, SemanticFramePackage packageValue) throws IOException {
        Objects.requireNonNull(destination, "destination");
        Manifest manifest = Manifest.from(packageValue);
        if (!manifest.complete() || !manifest.oracleValid()) {
            throw new IllegalArgumentException("only complete, oracle-verified G2 packages may be published");
        }
        Path parent = destination.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp");
        try {
            try (DataOutputStream output = new DataOutputStream(Files.newOutputStream(temporary,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))) {
                output.writeInt(MAGIC);
                output.writeInt(FORMAT_VERSION);
                manifest.write(output);
                SemanticPackageCodec.write(output, packageValue);
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicUnsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return manifest;
    }

    public static Manifest read(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        try (DataInputStream input = new DataInputStream(Files.newInputStream(source))) {
            if (input.readInt() != MAGIC) throw new IOException("invalid G2 package publication magic");
            if (input.readInt() != FORMAT_VERSION) throw new IOException("unsupported G2 publication format");
            return Manifest.read(input);
        }
    }

    /** Reads and verifies the complete package event stream from a publication artifact. */
    public static SemanticFramePackage readPackage(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        try (DataInputStream input = new DataInputStream(Files.newInputStream(source))) {
            if (input.readInt() != MAGIC) throw new IOException("invalid G2 package publication magic");
            if (input.readInt() != FORMAT_VERSION) throw new IOException("unsupported G2 publication format");
            Manifest expected = Manifest.read(input);
            SemanticFramePackage packageValue = SemanticPackageCodec.read(input);
            if (!expected.equals(Manifest.from(packageValue))) {
                throw new IOException("published G2 package manifest does not match encoded event stream expected="
                        + expected + " actual=" + Manifest.from(packageValue));
            }
            return packageValue;
        }
    }

    /** Clean-consumer verification: reruns the cached independent oracle and compares every attested scalar. */
    public static Verification verify(Path source, SemanticFramePackage packageValue) throws IOException {
        Manifest expected = read(source);
        if (packageValue == null) return Verification.failure("package is null");
        Manifest actual = Manifest.from(packageValue);
        return expected.equals(actual)
                ? Verification.ok()
                : Verification.failure("published G2 package attestation does not match package");
    }

    public record Verification(boolean valid, String failure) {
        private static Verification ok() { return new Verification(true, null); }
        private static Verification failure(String reason) { return new Verification(false, reason); }
    }

    public record Manifest(int schemaVersion, long packageId, long submitIndex, int eventCount,
            boolean complete, boolean worldPackage, long digest, long ownedBytes, long readThroughBytes,
            long leaseCount, long unavailableLeases, boolean oracleValid, long oracleEventCount,
            long oracleDrawCount, long oracleGenerationCount, long oracleAttachmentCheckpoints,
            long oracleParameterDigest) {
        private static Manifest from(SemanticFramePackage packageValue) {
            Objects.requireNonNull(packageValue, "packageValue");
            SemanticReplayOracle.Result oracle = packageValue.oracleVerification();
            return new Manifest(packageValue.schemaVersion(), packageValue.packageId(), packageValue.submitIndex(),
                    packageValue.eventCount(), packageValue.complete(), packageValue.worldPackage(),
                    packageValue.digest(), packageValue.ownershipProof().ownedBytes(),
                    packageValue.ownershipProof().readThroughBytes(), packageValue.ownershipProof().leaseCount(),
                    packageValue.ownershipProof().unavailableLeases(), oracle.valid(), oracle.eventCount(),
                    oracle.drawCount(), oracle.generationCount(), oracle.attachmentCheckpoints(),
                    oracle.parameterDigest());
        }

        private void write(DataOutputStream output) throws IOException {
            output.writeInt(schemaVersion);
            output.writeLong(packageId);
            output.writeLong(submitIndex);
            output.writeInt(eventCount);
            output.writeBoolean(complete);
            output.writeBoolean(worldPackage);
            output.writeLong(digest);
            output.writeLong(ownedBytes);
            output.writeLong(readThroughBytes);
            output.writeLong(leaseCount);
            output.writeLong(unavailableLeases);
            output.writeBoolean(oracleValid);
            output.writeLong(oracleEventCount);
            output.writeLong(oracleDrawCount);
            output.writeLong(oracleGenerationCount);
            output.writeLong(oracleAttachmentCheckpoints);
            output.writeLong(oracleParameterDigest);
        }

        private static Manifest read(DataInputStream input) throws IOException {
            int schema = input.readInt();
            long packageId = input.readLong();
            long submit = input.readLong();
            int events = input.readInt();
            boolean complete = input.readBoolean();
            boolean world = input.readBoolean();
            long digest = input.readLong();
            long owned = input.readLong();
            long readThrough = input.readLong();
            long leases = input.readLong();
            long unavailable = input.readLong();
            boolean oracle = input.readBoolean();
            long oracleEvents = input.readLong();
            long oracleDraws = input.readLong();
            long oracleGenerations = input.readLong();
            long checkpoints = input.readLong();
            long parameterDigest = input.readLong();
            if (schema != SemanticFramePackage.SCHEMA_VERSION || packageId <= 0L || submit < 0L || events < 0 || owned < 0L
                    || readThrough < 0L || leases < 0L || unavailable < 0L || oracleEvents < 0L
                    || oracleDraws < 0L || oracleGenerations < 0L || checkpoints < 0L) {
                throw new IOException("invalid G2 package publication fields");
            }
            return new Manifest(schema, packageId, submit, events, complete, world, digest, owned,
                    readThrough, leases, unavailable, oracle, oracleEvents, oracleDraws,
                    oracleGenerations, checkpoints, parameterDigest);
        }
    }
}
