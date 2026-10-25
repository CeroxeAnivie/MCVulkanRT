package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Host-side contract test for the bounded, platform-neutral G2 package. */
public final class SemanticPackageSelfTest {
    private SemanticPackageSelfTest() {
    }

    public static void main(String[] args) {
        testCompletePackageAndReplay();
        testLeaseInvalidationFailsClosed();
        testReadThroughLeaseFailsClosedOnRevisionChange();
        testReadThroughLeasePreservesSourcePosition();
        testReadThroughLeaseStabilizationPreservesByteOrder();
        testPackageStabilizesAllLeaseObjectsWithSameIdentity();
        testAttachmentlessRenderPassIsComplete();
        testRangeLeaseInvalidation();
        testRejectionCannotComplete();
        testMatrixAndEnvironmentFacts();
        testLinkedShaderAbiFacts();
        testLinkedUniformBlockReadRange();
        testUniformOwnershipSnapshotFeedsDynamicOracle();
        testStaleUniformDeclarationIsSupersededByDynamicBinding();
        testSourceWitnessMatchesDynamicUniformEncoding();
        testIndexedRangeOracleUsesDeclaredWidth();
        testIndexedDrawCanSpanOwnedSegments();
        testTextureLeaseSetIsAudited();
        testPipelineMustMatchLinkedInterface();
        testTextureWriteBoundsFailClosed();
        testTextureCopyBoundsFailClosed();
        testTextureRepeatAddressing();
        testStageInterfaceContractIsBounded();
        testStageInterfaceSourceParser();
        testDirectDrawRequiresPresent();
        testRenderPassIdentityIsRequired();
        testShaderSourceFactsAreStructured();
        testPipelineSourceMatchesShaderWitness();
        testLoadAttachmentNeedsContentWitness();
        testResourceRetirementRequiresConsumerAcknowledgement();
        System.out.println("SEMANTIC_PACKAGE_OK");
    }

    private static void testCompletePackageAndReplay() {
        SemanticEventArena arena = new SemanticEventArena();
        NativeReadLease payload = NativeReadLease.owned(ByteBuffer.wrap(new byte[12]), 12);
        SemanticOwnedRange vertexRange = new SemanticOwnedRange(
                new SemanticBufferRange(7L, 0L, 12L, 1L), payload);
        arena.append(SemanticEventType.BUFFER_WRITE, 7L, 0L, 12L, 0L, payload, vertexRange);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 20L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 9L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{20L}, 0L,
                        new long[]{123L}, 0L, true, true, false), null);
        SemanticPipelineFacts pipelineFacts = testPipelineFacts();
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipelineFacts, null);
        SemanticPipelineBindingFacts pipelineBinding = testPipelineBindingFacts(pipelineFacts);
        arena.append(SemanticEventType.SHADER_PREPARE, 11L, 0L, 1L, 0L,
                pipelineBinding.shaderInterface(), null);
        arena.append(SemanticEventType.PIPELINE_BIND, 9L, 10L, 11L, 12L, Long.valueOf(1L), pipelineBinding);
        arena.append(SemanticEventType.VERTEX_BIND, 9L, 0L, 7L, 0L, 12L, 1L, 4L,
                new SemanticVertexBinding(vertexRange, 4, 0), null);
        arena.append(SemanticEventType.DIRECT_DRAW, 9L, 0L, 0L, 3L, -1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 20L, 1L, 1L, 9L,
                new SemanticAttachmentFacts(20L, 1L, true, 123L, 9L, 456L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 11L, 800L, 600L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(1L, arena.seal());
        require(packageValue.complete(), "complete package was rejected: " + packageValue.oracleVerification().failure());
        final int[] events = {0};
        packageValue.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> events[0]++);
        require(events[0] == 12, "replay did not preserve event count");
        require(packageValue.digest() != 0L, "package digest was empty");
    }

    private static void testLeaseInvalidationFailsClosed() {
        NativeReadLease.State state = new NativeReadLease.State();
        NativeReadLease lease = NativeReadLease.readThrough(ByteBuffer.wrap(new byte[]{9, 8, 7}), state, 3);
        require(lease.readable(), "fresh read-through lease is not readable");
        state.advance();
        require(!lease.readable(), "stale read-through lease remained readable");

        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.DIRECT_DRAW, 1L, 0L, 0L, 3L, lease, null);
        arena.append(SemanticEventType.PRESENT, 1L, 1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
        require(!SemanticFramePackage.seal(1L, arena.seal()).complete(), "stale lease did not fail closed");
    }

    private static void testRangeLeaseInvalidation() {
        NativeReadLease.State state = new NativeReadLease.State();
        ByteBuffer bytes = ByteBuffer.allocate(32);
        NativeReadLease first = NativeReadLease.readThrough(bytes, state, 0L, 4);
        NativeReadLease second = NativeReadLease.readThrough(bytes, state, 8L, 4);
        require(first.readable() && second.readable(), "fresh range leases are not readable");
        state.invalidateRange(0L, 4L);
        require(!first.readable(), "overlapping range lease remained readable");
        require(second.readable(), "unmodified range lease was invalidated");
        NativeReadLease replacement = NativeReadLease.readThrough(bytes, state, 0L, 4);
        require(replacement.readable(), "new range lease inherited an old invalidation");

        NativeReadLease adjacent = NativeReadLease.readThrough(bytes, state, 4L, 4);
        require(adjacent.readable(), "adjacent range lease was not initially readable");
        state.invalidateRange(8L, 4L);
        require(adjacent.readable(), "adjacent range lease was incorrectly invalidated");
    }

    private static void testAttachmentlessRenderPassIsComplete() {
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 3L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 4, 4, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 3L, 0L, 0L, 0L, null, null);
        require(SemanticFramePackage.seal(3L, arena.seal()).structurallyComplete(),
                "attachmentless render pass was incorrectly rejected");
    }

    private static void testReadThroughLeaseFailsClosedOnRevisionChange() {
        NativeReadLease.State state = new NativeReadLease.State();
        ByteBuffer bytes = ByteBuffer.wrap(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        NativeReadLease lease = NativeReadLease.readThrough(bytes, state, 0L, bytes.remaining());
        require(lease.readable(), "fresh lease was not readable");
        long fingerprint = lease.contentFingerprint();
        state.invalidateRange(2L, 2L);
        require(!lease.readable(), "invalidated read-through lease remained readable");
        require(lease.contentFingerprint() == 0L, "invalidated lease exposed a content fingerprint");
        require(fingerprint != 0L, "fresh lease did not produce a fingerprint");
    }

    private static void testReadThroughLeasePreservesSourcePosition() {
        NativeReadLease.State state = new NativeReadLease.State();
        ByteBuffer source = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder());
        source.position(4);
        source.putFloat(1.25f).putFloat(-2.5f);
        source.position(4);
        NativeReadLease lease = NativeReadLease.readThrough(source, state, 0L, 8);
        require(Float.floatToIntBits(lease.readFloatAt(0)) == Float.floatToIntBits(1.25f),
                "zero-copy float read ignored the source position");
        require(Float.floatToIntBits(lease.readFloatAt(4)) == Float.floatToIntBits(-2.5f),
                "zero-copy second float read ignored the source position");
        require(lease.readIntAt(0) != 0, "zero-copy integer read lost the source bytes");
    }

    private static void testReadThroughLeaseStabilizationPreservesByteOrder() {
        NativeReadLease.State state = new NativeReadLease.State();
        ByteBuffer source = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder());
        source.putShort((short) 44).flip();
        NativeReadLease lease = NativeReadLease.readThrough(source, state, 0L, 2);
        SemanticOwnedRange range = new SemanticOwnedRange(new SemanticBufferRange(99L, 0L, 2L, 1L), lease);
        long stableHash = range.stableHash();
        require(lease.stabilizeInPlace(), "read-through lease did not stabilize");
        require(lease.kind() == NativeReadLease.Kind.OWNED_COPY,
                "stabilized lease did not become owned");
        require(lease.readUnsignedShortAt(0) == 44,
                "stabilized index payload changed byte order");
        require(range.stableHash() == stableHash,
                "owned-range identity hash changed during lease stabilization");
    }

    private static void testPackageStabilizesAllLeaseObjectsWithSameIdentity() {
        NativeReadLease.State state = new NativeReadLease.State();
        NativeReadLease parent = NativeReadLease.readThrough(ByteBuffer.wrap(new byte[]{1, 2, 3, 4}), state, 0L, 4);
        NativeReadLease slice = parent.slice(1, 2);
        require(parent.ownershipId() == slice.ownershipId(), "slice changed lease identity");
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.BUFFER_WRITE, 7L, 0L, 4L, 0L, parent, null);
        arena.append(SemanticEventType.BUFFER_WRITE, 7L, 1L, 2L, 0L, slice, null);
        arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
        SemanticFramePackage.seal(1L, arena.seal());
        require(parent.kind() == NativeReadLease.Kind.OWNED_COPY && slice.kind() == NativeReadLease.Kind.OWNED_COPY,
                "package seal stabilized only the first lease object for an identity");
        state.advance();
        require(parent.readable() && slice.readable(), "stabilized lease objects were invalidated by source revision");
    }

    private static void testRejectionCannotComplete() {
        SemanticEventArena arena = new SemanticEventArena();
        arena.reject("unknown indirect command source");
        arena.append(SemanticEventType.SUBMIT, 2L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 2L, 1L, 1L, 0L, null, null);
        require(!SemanticFramePackage.seal(2L, arena.seal()).complete(), "rejected package completed");
    }

    private static void testMatrixAndEnvironmentFacts() {
        float[] matrix = new float[16];
        matrix[0] = matrix[5] = matrix[10] = matrix[15] = 1.0f;
        SemanticViewState view = new SemanticViewState(MatrixLayout.COLUMN_MAJOR, matrix, matrix);
        SemanticEnvironmentState environment = new SemanticEnvironmentState(
                "ATMOSPHERIC", 0.1f, 0.2f, 0.3f, 1.0f,
                1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f);
        matrix[0] = 99.0f;
        require(view.viewMatrix()[0] == 1.0f, "view matrix was not made immutable");
        require(view.stableHash() != 0L && environment.stableHash() != 0L,
                "frame facts have no stable fingerprint");
    }

    private static void testLinkedShaderAbiFacts() {
        SemanticShaderInterface shader = new SemanticShaderInterface(
                new String[]{"Globals.model"}, new int[]{-1}, new int[]{35676},
                new int[]{0}, new int[]{0}, new int[]{0}, new int[]{0},
                new String[]{"Position"}, new int[]{0}, new int[]{35665}, 7L);
        require(shader.complete() && shader.stableHash() != 0L,
                "linked shader ABI facts were not retained");
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.SHADER_PREPARE, 4L, 1L, 1L, 1L, shader, null);
        arena.append(SemanticEventType.SUBMIT, 4L, 0L, 0L, 0L, null, null);
        require(SemanticReplayOracle.verify(SemanticFramePackage.seal(4L, arena.seal())).valid(),
                "independent oracle rejected linked shader ABI facts");
    }

    private static void testLinkedUniformBlockReadRange() {
        SemanticShaderInterface shader = new SemanticShaderInterface(
                new String[]{"Fog.color", "Fog.matrices", "Globals.value"},
                new int[]{-1, -1, -1},
                new int[]{35666, 35675, 5126},
                new int[]{1, 2, 1},
                new int[]{0, 0, 1},
                new int[]{0, 16, 0},
                new int[]{0, 64, 0},
                new int[]{0, 16, 0},
                new int[]{0, 0, 0},
                new int[]{16, 48, 4},
                new String[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], new int[0],
                0, true, 19L,
                new String[]{"Fog", "Globals"}, new int[]{192, 128});
        require(shader.complete(), "linked uniform member facts were rejected");
        require(shader.uniformBlockReadSize("Fog") == 128L,
                "matrix/array stride did not produce the active member end");
        require(shader.uniformBlockReadSize("Globals") == 4L,
                "single active member range was not retained");
        require(shader.uniformBlockReadSize("Inactive") == 0L,
                "missing uniform block was not treated as a linked no-op");
    }

    private static void testUniformOwnershipSnapshotFeedsDynamicOracle() {
        NativeReadLease lease = NativeReadLease.owned(ByteBuffer.allocate(16), 16);
        SemanticBufferRange declared = new SemanticBufferRange(44L, 0L, 16L, 2L);
        SemanticOwnedRange owned = new SemanticOwnedRange(declared, lease);
        SemanticOwnershipBinding binding = new SemanticOwnershipBinding(declared,
                new SemanticOwnershipSnapshot(44L, 2L, new SemanticOwnedRange[]{owned}));
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.RESOURCE_GENERATION, 44L, 2L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 1L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        // The binding snapshot is the only ownership witness in this package;
        // the write that produced it belongs to an earlier package.
        arena.append(SemanticEventType.UNIFORM_BIND, 1L, 44L, 16L, 0L, "Globals", binding);
        arena.appendDynamicUniform(1L, 16L, 44L, 0L, 2L, "Globals", null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(1L, arena.seal());
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(packageValue);
        require(result.valid(), "uniform ownership snapshot was not carried into dynamic oracle: "
                + result.failure());
    }

    private static void testStaleUniformDeclarationIsSupersededByDynamicBinding() {
        NativeReadLease staleLease = NativeReadLease.owned(ByteBuffer.allocate(16), 16);
        SemanticOwnedRange staleRange = new SemanticOwnedRange(
                new SemanticBufferRange(45L, 0L, 16L, 1L), staleLease);
        SemanticOwnedRangeSet staleSet = new SemanticOwnedRangeSet(staleRange.range(),
                new SemanticOwnedRange[]{staleRange});
        NativeReadLease currentLease = NativeReadLease.owned(ByteBuffer.allocate(16), 16);
        SemanticBufferRange currentRange = new SemanticBufferRange(45L, 0L, 16L, 2L);
        SemanticOwnershipBinding currentBinding = new SemanticOwnershipBinding(currentRange,
                new SemanticOwnershipSnapshot(45L, 2L,
                        new SemanticOwnedRange[]{new SemanticOwnedRange(currentRange, currentLease)}));
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.RESOURCE_GENERATION, 45L, 2L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 2L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        // The backing declaration is stale, but the dynamic slice below is a
        // complete current-generation replacement.
        arena.append(SemanticEventType.UNIFORM_BIND, 2L, 45L, 16L, 0L, "Globals", staleSet);
        arena.appendDynamicUniform(2L, 16L, 45L, 0L, 2L, "Globals", currentBinding);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 2L, 0L, 0L, 0L, null, null);
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(
                SemanticFramePackage.seal(2L, arena.seal()));
        require(result.valid(), "stale uniform declaration blocked dynamic replacement: " + result.failure());
    }

    private static void testSourceWitnessMatchesDynamicUniformEncoding() {
        NativeReadLease lease = NativeReadLease.owned(ByteBuffer.allocate(16), 16);
        SemanticBufferRange range = new SemanticBufferRange(46L, 0L, 16L, 1L);
        SemanticOwnershipBinding binding = new SemanticOwnershipBinding(range,
                new SemanticOwnershipSnapshot(46L, 1L,
                        new SemanticOwnedRange[]{new SemanticOwnedRange(range, lease)}));
        SemanticEventArena arena = new SemanticEventArena();
        SemanticSourceWitness.Recorder recorder = new SemanticSourceWitness.Recorder();
        arena.append(SemanticEventType.RESOURCE_GENERATION, 46L, 1L, 0L, 0L, null, null);
        recorder.record(SemanticEventType.RESOURCE_GENERATION, 46L, 1L, 0L, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 3L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        recorder.record(SemanticEventType.RENDER_PASS_BEGIN, 3L, 0L, 0L, 0L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        arena.append(SemanticEventType.UNIFORM_BIND, 3L, 46L, 16L, 0L, "Globals", binding);
        recorder.record(SemanticEventType.UNIFORM_BIND, 3L, 46L, 16L, 0L, 0L, 0L, 0L, "Globals", binding);
        arena.appendDynamicUniform(3L, 16L, 46L, 0L, 1L, "Globals", binding);
        recorder.record(SemanticEventType.DYNAMIC_UNIFORM, 3L, 16L, 0L, 0L, 46L, 0L, 1L,
                "Globals", binding);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        recorder.record(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, 0L, 0L, 0L, null, null);
        SemanticSourceWitness witness = recorder.snapshot();
        arena.append(SemanticEventType.SOURCE_WITNESS, witness.eventCount(), witness.drawCount(),
                witness.attachmentCount(), witness.digest(), witness, null);
        arena.append(SemanticEventType.SUBMIT, 3L, 0L, 0L, 0L, null, null);
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(
                SemanticFramePackage.seal(3L, arena.seal()));
        require(result.valid(), "source witness diverged for dynamic uniform encoding: " + result.failure());
    }

    private static void testIndexedRangeOracleUsesDeclaredWidth() {
        ByteBuffer vertices = ByteBuffer.allocate(12);
        NativeReadLease vertexLease = NativeReadLease.owned(vertices, 12);
        SemanticOwnedRange vertexRange = new SemanticOwnedRange(
                new SemanticBufferRange(31L, 0L, 12L, 1L), vertexLease);
        ByteBuffer indices = ByteBuffer.allocate(6).order(ByteOrder.nativeOrder());
        indices.putShort((short)0).putShort((short)2).putShort((short)1).flip();
        NativeReadLease indexLease = NativeReadLease.owned(indices, 6);
        SemanticOwnedRange indexRange = new SemanticOwnedRange(
                new SemanticBufferRange(32L, 0L, 6L, 1L), indexLease);
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.BUFFER_WRITE, 31L, 0L, 12L, 0L, vertexLease, vertexRange);
        arena.append(SemanticEventType.BUFFER_WRITE, 32L, 0L, 6L, 0L, indexLease, indexRange);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 41L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{1L}, 0L,
                        new long[]{1L}, 0L, true, true, false), null);
        SemanticPipelineFacts pipelineFacts = testPipelineFacts();
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipelineFacts, null);
        arena.append(SemanticEventType.PIPELINE_BIND, 41L, 10L, 11L, 12L, Long.valueOf(1L),
                testPipelineBindingFacts(pipelineFacts));
        arena.append(SemanticEventType.VERTEX_BIND, 41L, 0L, 12L, 0L,
                new SemanticVertexBinding(vertexRange, 4, 0), null);
        arena.append(SemanticEventType.INDEX_BIND, 41L, 32L, 0L, 0L, indexRange, null);
        arena.append(SemanticEventType.DIRECT_DRAW, 41L, 0L, 0L, 3L, 0L, 1L, 0L, null, null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 1L, 1L, 1L, 41L,
                new SemanticAttachmentFacts(1L, 1L, true, 2L, 41L, 3L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 1L, 1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 5L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(5L, arena.seal());
        require(packageValue.structurallyComplete(), "16-bit indexed draw was rejected: "
                + SemanticReplayOracle.verify(packageValue).failure());
    }

    private static void testIndexedDrawCanSpanOwnedSegments() {
        ByteBuffer vertices = ByteBuffer.allocate(36);
        NativeReadLease firstVertexLease = NativeReadLease.owned(vertices.duplicate(), 24);
        ByteBuffer secondVertexBytes = vertices.duplicate();
        secondVertexBytes.position(12);
        NativeReadLease secondVertexLease = NativeReadLease.owned(secondVertexBytes, 12);
        SemanticOwnedRange firstVertexRange = new SemanticOwnedRange(
                new SemanticBufferRange(81L, 0L, 24L, 1L), firstVertexLease);
        SemanticOwnedRange secondVertexRange = new SemanticOwnedRange(
                new SemanticBufferRange(81L, 24L, 12L, 1L), secondVertexLease);
        ByteBuffer indices = ByteBuffer.allocate(6).order(ByteOrder.nativeOrder());
        indices.putShort((short)0).putShort((short)1).putShort((short)2).flip();
        NativeReadLease indexLease = NativeReadLease.owned(indices, 6);
        SemanticOwnedRange indexRange = new SemanticOwnedRange(
                new SemanticBufferRange(82L, 0L, 6L, 1L), indexLease);
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.BUFFER_WRITE, 81L, 0L, 24L, 0L, firstVertexLease, firstVertexRange);
        arena.append(SemanticEventType.BUFFER_WRITE, 81L, 24L, 12L, 0L, secondVertexLease, secondVertexRange);
        arena.append(SemanticEventType.BUFFER_WRITE, 82L, 0L, 6L, 0L, indexLease, indexRange);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 91L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{1L}, 0L,
                        new long[]{1L}, 0L, true, true, false), null);
        SemanticPipelineFacts pipelineFacts = testPipelineFacts();
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipelineFacts, null);
        SemanticShaderInterface linkedShader = new SemanticShaderInterface(
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], 12L);
        arena.append(SemanticEventType.SHADER_PREPARE, 11L, 0L, 1L, 0L, linkedShader, null);
        arena.append(SemanticEventType.PIPELINE_BIND, 91L, 10L, 11L, 12L, Long.valueOf(1L),
                testPipelineBindingFacts(pipelineFacts));
        arena.append(SemanticEventType.VERTEX_BIND, 91L, 0L, 81L, 0L, 36L, 1L,
                packVertexFactsForSelfTest(12),
                new SemanticVertexBinding(new SemanticBufferRange(81L, 0L, 36L, 1L),
                        new SemanticOwnershipSnapshot(81L, 1L,
                                new SemanticOwnedRange[]{firstVertexRange, secondVertexRange}), 12, 0), null);
        arena.append(SemanticEventType.INDEX_BIND, 91L, 82L, 0L, 0L, indexRange, null);
        arena.append(SemanticEventType.DIRECT_DRAW, 91L, 0L, 0L, 3L, 0L, 1L, 0L, null, null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 1L, 1L, 1L, 91L,
                new SemanticAttachmentFacts(1L, 1L, true, 2L, 91L, 3L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 1L, 1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 92L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(92L, arena.seal());
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(packageValue);
        require(packageValue.structurallyComplete() && result.valid(),
                "indexed draw crossing adjacent ownership segments was rejected: " + result.failure());
    }

    private static long packVertexFactsForSelfTest(int stride) {
        return stride & 0xffffL;
    }

    private static void testTextureLeaseSetIsAudited() {
        NativeReadLease first = NativeReadLease.owned(ByteBuffer.wrap(new byte[]{1, 2}), 2);
        NativeReadLease second = NativeReadLease.owned(ByteBuffer.wrap(new byte[]{3, 4}), 2);
        SemanticTextureInput texture = new SemanticTextureInput(51L, 2L, 9L,
                new NativeReadLease[]{first, second});
        require(texture.complete() && texture.leases().length == 2,
                "texture ownership set was not retained");
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.TEXTURE_CREATE, 51L, 0L, 1L, 1L,
                new SemanticTextureDescription(0, "RGBA8", 4, 1, 1, 1, 1, 1, "TEXTURE_2D", "COLOR"), null);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 51L, 2L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SAMPLER_CREATE, 61L, 0L, 0L, 0L,
                "CLAMP_TO_EDGE/CLAMP_TO_EDGE/NEAREST/NEAREST", null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 1L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{1L}, 0L,
                        new long[]{1L}, 0L, true, true, false), null);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 1L, 1L, 0L, 0L, null, null);
        SemanticPipelineFacts pipelineFacts = testPipelineFacts();
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipelineFacts, null);
        arena.append(SemanticEventType.PIPELINE_BIND, 1L, 10L, 11L, 12L, Long.valueOf(0L),
                testPipelineBindingFacts(pipelineFacts));
        SemanticShaderInterface linked = new SemanticShaderInterface(
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], 12L);
        arena.append(SemanticEventType.SHADER_PREPARE, 11L, 0L, 1L, 0L, linked, null);
        arena.append(SemanticEventType.TEXTURE_BIND, 1L, 51L, 61L, 0L, "albedo", texture);
        // CFR uses (null, null) as the ordered sampler-unbind operation.
        // The reverse oracle must remove the previous name/resource binding,
        // not report a missing texture input.
        arena.append(SemanticEventType.TEXTURE_BIND, 1L, 0L, 0L, 0L, "albedo", null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 1L, 1L, 1L, 1L,
                new SemanticAttachmentFacts(1L, 1L, true, 2L, 1L, 3L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 1L, 1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 6L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(6L, arena.seal());
        require(packageValue.structurallyComplete(), "multi-lease texture package was rejected");
        SemanticFrameAudit.Result audit = SemanticFrameAudit.audit(packageValue);
        require(audit.valid(), "multi-lease texture audit failed: " + audit.failure());
        require(packageValue.assets().size() >= 2, "binding leases were omitted from package asset ownership");
    }

    private static void testPipelineMustMatchLinkedInterface() {
        SemanticEventArena arena = new SemanticEventArena();
        SemanticPipelineFacts pipeline = testPipelineFacts();
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 9L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{1L}, 0L,
                        new long[]{1L}, 0L, true, true, false), null);
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipeline, null);
        arena.append(SemanticEventType.PIPELINE_BIND, 9L, 10L, 11L, 12L, Long.valueOf(0L),
                testPipelineBindingFacts(pipeline));
        arena.append(SemanticEventType.RESOURCE_GENERATION, 1L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 1L, 1L, 1L, 9L,
                new SemanticAttachmentFacts(1L, 1L, true, 2L, 9L, 3L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 7L, 0L, 0L, 0L, null, null);
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(SemanticFramePackage.seal(7L, arena.seal()));
        require(!result.valid() && result.failure().contains("linked shader"),
                "pipeline without linked shader ABI was accepted: " + result.failure());
    }

    private static void testTextureWriteBoundsFailClosed() {
        SemanticEventArena arena = new SemanticEventArena();
        SemanticTextureDescription description = new SemanticTextureDescription(
                0, "RGBA8", 4, 4, 4, 1, 1, 1, "TEXTURE_2D", "COLOR");
        NativeReadLease payload = NativeReadLease.owned(ByteBuffer.allocate(16), 16);
        arena.append(SemanticEventType.TEXTURE_CREATE, 70L, 0L, 4L, 4L, description, null);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 70L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.TEXTURE_WRITE, 70L, 0L, 0L, (3L << 32) ^ 3L,
                new SemanticTextureWriteFacts(3, 3, 2, 2, 4, 4, 1, 1, 4), payload);
        arena.append(SemanticEventType.SUBMIT, 8L, 0L, 0L, 0L, null, null);
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(SemanticFramePackage.seal(8L, arena.seal()));
        require(!result.valid() && result.failure().contains("texture write"),
                "out-of-bounds texture write was accepted");
    }

    private static void testTextureCopyBoundsFailClosed() {
        SemanticTextureDescription description = new SemanticTextureDescription(
                0, "RGBA8", 4, 4, 4, 1, 1, 1, "TEXTURE_2D", "COLOR");
        NativeReadLease payload = NativeReadLease.owned(ByteBuffer.allocate(64), 64);
        SemanticTextureCopyFacts copy = new SemanticTextureCopyFacts(
                70L, 1L, 71L, 1L, 0, 0, 3, 3, 2, 2,
                0, 0, 0, 0, new NativeReadLease[]{payload},
                new SemanticTextureCoverage[]{new SemanticTextureCoverage(0, 0, 0, 0, 4, 4)},
                null, null, SemanticTextureCopyFacts.Direction.TEXTURE_TO_TEXTURE,
                description, description);
        require(!copy.complete(), "out-of-bounds texture copy was accepted");
    }

    private static void testTextureRepeatAddressing() {
        try {
            Class<?> oracle = Class.forName("top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle");
            java.lang.reflect.Method method = oracle.getDeclaredMethod("texturePointCovered",
                    SemanticTextureInput.class, float.class, float.class, int.class);
            method.setAccessible(true);
            NativeReadLease lease = NativeReadLease.emptyOwned();
            SemanticTextureInput repeat = new SemanticTextureInput(91L, 1L, 1L,
                    new NativeReadLease[]{lease}, new SemanticTextureCoverage[]{
                            new SemanticTextureCoverage(0, 0, 0, 0, 1, 1)}, false,
                    2, 2, 1, 1, 1, 1);
            require((Boolean)method.invoke(null, repeat, 1.0f, 1.0f, 0),
                    "repeat addressing did not wrap the normalized edge coordinate");
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("texture addressing self-test could not run", exception);
        }
    }

    private static void testStageInterfaceContractIsBounded() {
        SemanticStageInterfaceFacts duplicateLocation = new SemanticStageInterfaceFacts(
                new String[]{"a", "b"}, new String[]{"vec4", "vec4"}, new int[]{2, 2}, new int[]{0, 0});
        require(!duplicateLocation.complete(), "duplicate linked varying locations were accepted");
        SemanticStageInterfaceFacts valid = new SemanticStageInterfaceFacts(
                new String[]{"a"}, new String[]{"vec4"}, new int[]{2}, new int[]{0});
        require(valid.complete(), "valid linked varying facts were rejected");
    }

    private static void testStageInterfaceSourceParser() {
        String vertex = "layout(location = 0) smooth out vec3 vertexColor;";
        String fragment = "layout(location = 0) smooth in vec3 vertexColor;";
        try {
            java.lang.reflect.Method method = Class.forName(
                    "top.ceroxe.mcvulkanrt.bridge.SemanticCaptureCoordinator")
                    .getDeclaredMethod("stageInterfaceFacts", String.class, String.class);
            method.setAccessible(true);
            Object value = method.invoke(null, vertex, fragment);
            require(value instanceof SemanticStageInterfaceFacts,
                    "varying source parser did not produce a stage contract");
            SemanticStageInterfaceFacts facts = (SemanticStageInterfaceFacts) value;
            require(facts.complete() && facts.names().length == 1
                            && "vertexColor".equals(facts.names()[0])
                            && "vec3".equals(facts.types()[0])
                            && facts.locations()[0] == 0,
                    "varying source parser lost type/name/location facts");
            require(method.invoke(null,
                    "layout(location = 0) smooth out vec4 vertexColor;", fragment) == null,
                    "varying source parser accepted a type mismatch");
            Object implicit = method.invoke(null,
                    "smooth out vec3 animation;", "smooth in vec3 animation;");
            require(implicit instanceof SemanticStageInterfaceFacts implicitFacts
                            && implicitFacts.complete() && implicitFacts.locations()[0] == 0,
                    "matching implicit varying did not receive a deterministic canonical location");
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("varying source parser failed without a rejection", exception);
        }
    }

    private static void testDirectDrawRequiresPresent() {
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.DIRECT_DRAW, 41L, 0L, 0L, 0L, -1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 41L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(41L, arena.seal());
        require(!packageValue.complete(), "direct draw without present was accepted as complete");
        require(!SemanticReplayOracle.verify(packageValue).valid(),
                "independent oracle accepted direct draw without a render pass");
    }

    private static void testRenderPassIdentityIsRequired() {
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 0L, 0L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[0], 0L,
                        new long[0], 0L, true, true, false), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 42L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(42L, arena.seal());
        require(!packageValue.complete(), "zero render-pass identity was accepted");
        require(!SemanticReplayOracle.verify(packageValue).valid(),
                "independent oracle accepted zero render-pass identity");
    }

    private static void testShaderSourceFactsAreStructured() {
        SemanticShaderSourceFacts source = new SemanticShaderSourceFacts(
                "test:shader", "VERTEX", "FOG=true", "main",
                "#version 330\nvoid main() { gl_Position = vec4(0.0); }");
        require(source.complete() && source.stableHash() != 0L,
                "valid shader source facts were rejected");
        SemanticEventArena valid = new SemanticEventArena();
        valid.append(SemanticEventType.SHADER_PREPARE, 0L, 0L, 0L, 0L, source, null);
        valid.append(SemanticEventType.SUBMIT, 43L, 0L, 0L, 0L, null, null);
        SemanticFramePackage validPackage = SemanticFramePackage.seal(43L, valid.seal());
        require(validPackage.complete() && SemanticReplayOracle.verify(validPackage).valid(),
                "structured shader source facts were not accepted");

        SemanticEventArena invalid = new SemanticEventArena();
        invalid.append(SemanticEventType.SHADER_PREPARE, 0L, 0L, 0L, 0L,
                "shader\nDEFINES\nsource", null);
        invalid.append(SemanticEventType.SUBMIT, 44L, 0L, 0L, 0L, null, null);
        SemanticFramePackage invalidPackage = SemanticFramePackage.seal(44L, invalid.seal());
        require(!invalidPackage.complete() && !SemanticReplayOracle.verify(invalidPackage).valid(),
                "opaque shader source facts were accepted");
    }

    private static void testPipelineSourceMatchesShaderWitness() {
        SemanticEventArena arena = new SemanticEventArena();
        SemanticRenderPassFacts pass = new SemanticRenderPassFacts(0, 0, 1, 1,
                new long[0], 0L, new long[0], 0L, true, true, false);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 51L, 0L, 0L, 0L, pass, null);
        SemanticPipelineFacts pipeline = testPipelineFacts();
        String vertex = "#version 330\\nvoid main() { gl_Position = vec4(0.0); }";
        String fragment = "#version 330\\nout vec4 Color; void main() { Color = vec4(1.0); }";
        arena.append(SemanticEventType.SHADER_PREPARE, 0L, 0L, 0L, 0L,
                new SemanticShaderSourceFacts("test:vertex", "VERTEX", "", "main", vertex), null);
        arena.append(SemanticEventType.SHADER_PREPARE, 1L, 0L, 0L, 0L,
                new SemanticShaderSourceFacts("test:fragment", "FRAGMENT", "", "main", fragment), null);
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipeline, null);
        SemanticShaderInterface shader = new SemanticShaderInterface(
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], 12L);
        SemanticPipelineBindingFacts mismatched = new SemanticPipelineBindingFacts(pipeline, shader,
                SemanticStageInterfaceFacts.empty(), vertex + " mismatch", fragment);
        arena.append(SemanticEventType.PIPELINE_BIND, 51L, 10L, 11L, 12L, Long.valueOf(0L), mismatched);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 51L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(51L, arena.seal());
        require(!SemanticReplayOracle.verify(packageValue).valid(),
                "pipeline source mismatch was accepted by independent oracle");
    }

    private static void testLoadAttachmentNeedsContentWitness() {
        SemanticEventArena arena = new SemanticEventArena();
        arena.append(SemanticEventType.TEXTURE_CREATE, 61L, 0L, 1L, 1L,
                new SemanticTextureDescription(0, "RGBA8", 4, 1, 1, 1, 1, 1,
                        "TEXTURE_2D", "COLOR"), null);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 61L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 62L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{61L}, 0L,
                        new long[]{0L}, 0L, true, true, false), null);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 61L, 1L, 1L, 62L,
                new SemanticAttachmentFacts(61L, 1L, true, 3L, 62L, 4L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 62L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(62L, arena.seal());
        require(packageValue.structurallyComplete(), "load attachment fixture failed structural sealing");
        SemanticReplayOracle.Result result = SemanticReplayOracle.verify(packageValue);
        require(!result.valid() && result.failure().contains("LOAD attachment"),
                "load attachment without prior content witness was accepted");
    }

    private static void testResourceRetirementRequiresConsumerAcknowledgement() {
        SemanticResourceRetirement ledger = new SemanticResourceRetirement(1);
        ledger.request(91L, 3L);
        require(ledger.canRetire(91L, 3L), "retirement request was not recorded");
        require(!ledger.acknowledge(91L, 2L), "wrong generation acknowledged retirement");
        require(ledger.pendingCount() == 1, "wrong-generation acknowledgement cleared retirement");
        require(ledger.acknowledge(91L, 3L), "exact consumer acknowledgement was rejected");
        require(ledger.pendingCount() == 0, "retirement remained pending after acknowledgement");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static SemanticPipelineFacts testPipelineFacts() {
        return new SemanticPipelineFacts("test:pipeline", "test:vertex", "test:fragment", "TRIANGLES", true,
                "FILL", "GREATER_THAN_OR_EQUAL", true, 0.0f, 0.0f,
                new SemanticColorTarget[]{new SemanticColorTarget("RGBA8_UNORM", 15, "NONE")});
    }

    private static SemanticPipelineBindingFacts testPipelineBindingFacts(SemanticPipelineFacts pipeline) {
        SemanticShaderInterface shader = new SemanticShaderInterface(
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], 12L);
        return new SemanticPipelineBindingFacts(pipeline, shader, SemanticStageInterfaceFacts.empty(),
                "#version 330\\nvoid main() { gl_Position = vec4(0.0); }",
                "#version 330\\nout vec4 Color; void main() { Color = vec4(1.0); }");
    }
}
