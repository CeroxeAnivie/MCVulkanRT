package top.ceroxe.mcvulkanrt.semantic;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Binary codec for the complete immutable G2 event stream and owned payloads. */
final class SemanticPackageCodec {
    private static final int CODEC_VERSION = 2;
    private static final int MAX_REFS = SemanticEventArena.MAX_REFERENCES;
    private static final int MAX_PAYLOAD = 256 << 20;
    private static final int MAX_STRING_BYTES = 16 << 20;

    private SemanticPackageCodec() {
    }

    static void write(DataOutputStream out, SemanticFramePackage value) throws IOException {
        List<Event> events = new ArrayList<>(Math.min(value.eventCount(), SemanticEventArena.MAX_EVENTS));
        IdentityHashMap<Object, Integer> ids = new IdentityHashMap<>();
        value.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> {
            events.add(new Event(type, a, b, c, d, e, f, g, ref0, ref1));
            id(ref0, ids);
            id(ref1, ids);
        });
        out.writeInt(CODEC_VERSION);
        out.writeLong(value.packageId());
        out.writeLong(value.submitIndex());
        out.writeInt(events.size());
        out.writeInt(ids.size());
        Object[] refs = new Object[ids.size()];
        for (var entry : ids.entrySet()) refs[entry.getValue() - 1] = entry.getKey();
        for (Object ref : refs) writeRef(out, ref);
        for (Event event : events) {
            out.writeByte(event.type.ordinal());
            out.writeLong(event.a); out.writeLong(event.b); out.writeLong(event.c); out.writeLong(event.d);
            out.writeLong(event.e); out.writeLong(event.f); out.writeLong(event.g);
            out.writeInt(refId(event.ref0, ids)); out.writeInt(refId(event.ref1, ids));
        }
    }

    static SemanticFramePackage read(DataInputStream in) throws IOException {
        if (in.readInt() != CODEC_VERSION) throw new IOException("unsupported G2 package codec version");
        long packageId = in.readLong();
        long submitIndex = in.readLong();
        int eventCount = bounded(in.readInt(), SemanticEventArena.MAX_EVENTS, "event count");
        int refCount = bounded(in.readInt(), MAX_REFS, "reference count");
        Object[] refs = new Object[refCount];
        for (int i = 0; i < refCount; i++) refs[i] = readRef(in);
        SemanticEventArena arena = new SemanticEventArena();
        for (int i = 0; i < eventCount; i++) {
            int ordinal = in.readUnsignedByte();
            if (ordinal >= SemanticEventType.values().length) throw new IOException("invalid event type");
            long a = in.readLong(), b = in.readLong(), c = in.readLong(), d = in.readLong();
            long e = in.readLong(), f = in.readLong(), g = in.readLong();
            Object ref0 = ref(refs, in.readInt()), ref1 = ref(refs, in.readInt());
            arena.append(SemanticEventType.values()[ordinal], a, b, c, d, e, f, g, ref0, ref1);
        }
        return SemanticFramePackage.reconstitute(packageId, submitIndex, arena.seal());
    }

    private static int id(Object value, IdentityHashMap<Object, Integer> ids) {
        if (value == null || ids.containsKey(value)) return value == null ? 0 : ids.get(value);
        if (ids.size() >= MAX_REFS) throw new IllegalStateException("package reference bound exceeded");
        int id = ids.size() + 1;
        ids.put(value, id);
        return id;
    }

    private static int refId(Object value, IdentityHashMap<Object, Integer> ids) {
        return value == null ? 0 : ids.getOrDefault(value, 0);
    }

    private static Object ref(Object[] refs, int id) throws IOException {
        if (id < 0 || id > refs.length) throw new IOException("invalid package reference id");
        return id == 0 ? null : refs[id - 1];
    }

    private static int bounded(int value, int max, String label) throws IOException {
        if (value < 0 || value > max) throw new IOException("invalid " + label);
        return value;
    }

    private static void writeRef(DataOutputStream out, Object value) throws IOException {
        if (value == null) { out.writeByte(0); return; }
        if (value instanceof String s) { out.writeByte(1); writeString(out, s); return; }
        if (value instanceof String[] values) { out.writeByte(41); out.writeInt(values.length); for (String v : values) { if (v == null) throw new IOException("null string fact"); writeString(out, v); } return; }
        if (value instanceof Long l) { out.writeByte(2); out.writeLong(l); return; }
        if (value instanceof NativeReadLease lease) {
            if (!lease.readable() || lease.length() > MAX_PAYLOAD) throw new IOException("unreadable package lease");
            ByteBuffer bytes = lease.openReadOnly(); int length = bytes.remaining();
            out.writeByte(3); out.writeLong(lease.ownershipId()); out.writeInt(length); for (int i = 0; i < length; i++) out.writeByte(bytes.get(bytes.position() + i));
            return;
        }
        if (value instanceof long[] values) { out.writeByte(4); out.writeInt(values.length); for (long v : values) out.writeLong(v); return; }
        if (value instanceof int[] values) { out.writeByte(5); out.writeInt(values.length); for (int v : values) out.writeInt(v); return; }
        if (value instanceof float[] values) { out.writeByte(25); out.writeInt(values.length); for (float v : values) out.writeInt(Float.floatToRawIntBits(v)); return; }
        if (value instanceof NativeReadLease[] values) { out.writeByte(6); out.writeInt(values.length); for (var v : values) writeRef(out, v); return; }
        if (value instanceof SemanticOwnedRange[] values) { out.writeByte(26); out.writeInt(values.length); for (var v : values) writeRef(out, v); return; }
        if (value instanceof SemanticVertexAttribute[] values) { out.writeByte(27); out.writeInt(values.length); for (var v : values) writeRef(out, v); return; }
        if (value instanceof SemanticTextureCoverage[] values) { out.writeByte(28); out.writeInt(values.length); for (var v : values) writeRef(out, v); return; }
        if (value instanceof SemanticColorTarget[] values) { out.writeByte(42); out.writeInt(values.length); for (var v : values) writeRef(out, v); return; }
        if (value instanceof SemanticLoadOp[] values) { out.writeByte(29); out.writeInt(values.length); for (var v : values) out.writeInt(v.ordinal()); return; }
        if (value instanceof SemanticStoreOp[] values) { out.writeByte(30); out.writeInt(values.length); for (var v : values) out.writeInt(v.ordinal()); return; }
        if (value instanceof SemanticBufferRange v) { out.writeByte(7); out.writeLong(v.bufferId()); out.writeLong(v.offset()); out.writeLong(v.length()); out.writeLong(v.generation()); return; }
        if (value instanceof SemanticOwnedRange v) { out.writeByte(8); writeRef(out, v.range()); writeRef(out, v.lease()); return; }
        if (value instanceof SemanticOwnedRangeSet v) { out.writeByte(9); writeRef(out, v.declaredRange()); writeRef(out, v.segments()); return; }
        if (value instanceof SemanticOwnershipBinding v) { out.writeByte(10); writeRef(out, v.declaredRange()); writeRef(out, v.snapshot()); return; }
        if (value instanceof SemanticOwnershipSnapshot v) { out.writeByte(11); out.writeLong(v.bufferId()); out.writeLong(v.generation()); writeRef(out, v.segments()); return; }
        if (value instanceof SemanticVertexBinding v) { out.writeByte(12); writeRef(out, v.declaredRange()); writeRef(out, v.ownership()); out.writeInt(v.stride()); out.writeInt(v.stepRate()); out.writeInt(v.uvOffset()); out.writeInt(v.uvFormatOrdinal()); writeRef(out, v.attributes()); return; }
        if (value instanceof SemanticVertexAttribute v) { out.writeByte(13); writeString(out, v.name()); out.writeInt(v.offset()); writeString(out, v.format()); return; }
        if (value instanceof SemanticTextureDescription v) { out.writeByte(14); out.writeInt(v.usage()); writeString(out, v.format()); out.writeInt(v.blockSize()); out.writeInt(v.width()); out.writeInt(v.height()); out.writeInt(v.depthOrLayers()); out.writeInt(v.mipLevels()); out.writeInt(v.sampleCount()); writeString(out, v.dimension()); writeString(out, v.aspect()); return; }
        if (value instanceof SemanticTextureInput v) { out.writeByte(15); out.writeLong(v.resourceId()); out.writeLong(v.generation()); out.writeLong(v.contentFingerprint()); writeRef(out, v.leases()); writeRef(out, v.coverage()); out.writeBoolean(v.fullCoverage()); out.writeInt(v.width()); out.writeInt(v.height()); out.writeInt(v.mipLevels()); out.writeInt(v.samplerFilter()); out.writeInt(v.addressModeU()); out.writeInt(v.addressModeV()); return; }
        if (value instanceof SemanticTextureCoverage v) { out.writeByte(16); out.writeInt(v.mip()); out.writeInt(v.layer()); out.writeInt(v.x()); out.writeInt(v.y()); out.writeInt(v.width()); out.writeInt(v.height()); return; }
        if (value instanceof SemanticMultiDrawPayload v) { out.writeByte(17); writeRef(out, v.firstIndexOffsets()); writeRef(out, v.counts()); writeRef(out, v.vertexOffsets()); return; }
        if (value instanceof SemanticDeferredUniform v) { out.writeByte(18); out.writeLong(v.bufferId()); out.writeLong(v.length()); out.writeLong(v.generation()); return; }
        if (value instanceof SemanticScissorFacts v) { out.writeByte(19); out.writeBoolean(v.enabled()); out.writeInt(v.x()); out.writeInt(v.y()); out.writeInt(v.width()); out.writeInt(v.height()); return; }
        if (value instanceof SemanticAttachmentFacts v) { out.writeByte(20); out.writeLong(v.resourceId()); out.writeLong(v.generation()); out.writeBoolean(v.known()); out.writeLong(v.contentFingerprint()); out.writeLong(v.passId()); out.writeLong(v.writeDigest()); out.writeLong(v.writeCount()); return; }
        if (value instanceof SemanticContentWitness v) { out.writeByte(43); out.writeLong(v.resourceId()); out.writeLong(v.generation()); out.writeLong(v.contentFingerprint()); return; }
        if (value instanceof SemanticTextureWriteFacts v) { out.writeByte(21); out.writeInt(v.x()); out.writeInt(v.y()); out.writeInt(v.width()); out.writeInt(v.height()); out.writeInt(v.textureWidth()); out.writeInt(v.textureHeight()); out.writeInt(v.depthOrLayers()); out.writeInt(v.mipLevels()); out.writeInt(v.blockSize()); return; }
        if (value instanceof SemanticRenderPassClearValues v) { out.writeByte(22); writeRef(out, v.colorRgba()); out.writeDouble(v.depth()); out.writeBoolean(v.depthPresent()); return; }
        if (value instanceof SemanticRenderPassFacts v) { out.writeByte(23); out.writeInt(v.x()); out.writeInt(v.y()); out.writeInt(v.width()); out.writeInt(v.height()); writeRef(out, v.colorAttachmentIds()); out.writeLong(v.depthAttachmentId()); writeRef(out, v.colorClearDigests()); out.writeLong(v.depthClearDigest()); out.writeBoolean(v.storeKnown()); out.writeBoolean(v.resolveKnown()); out.writeBoolean(v.resolveUsed()); writeRef(out, v.colorLoadOps()); writeRef(out, v.colorStoreOps()); out.writeInt(v.depthLoadOp().ordinal()); out.writeInt(v.depthStoreOp().ordinal()); writeRef(out,v.colorResolveAttachmentIds()); writeRef(out,v.colorAttachmentMipLevels()); writeRef(out,v.colorAttachmentLayers()); out.writeInt(v.depthAttachmentMipLevel()); out.writeInt(v.depthAttachmentLayer()); return; }
        if (value instanceof SemanticShaderSourceFacts v) { out.writeByte(24); writeString(out, v.shaderId()); writeString(out, v.stage()); writeString(out, v.defines()); writeString(out, v.entryPoint()); writeString(out, v.source()); return; }
        if (value instanceof SemanticStageInterfaceFacts v) { out.writeByte(31); writeRef(out,v.names()); writeRef(out,v.types()); writeRef(out,v.locations()); writeRef(out,v.interpolation()); return; }
        if (value instanceof SemanticShaderInterface v) { out.writeByte(32); writeRef(out,v.uniformNames()); writeRef(out,v.uniformLocations()); writeRef(out,v.uniformTypes()); writeRef(out,v.uniformArraySizes()); writeRef(out,v.uniformBlockIndices()); writeRef(out,v.uniformOffsets()); writeRef(out,v.uniformArrayStrides()); writeRef(out,v.uniformMatrixStrides()); writeRef(out,v.uniformRowMajor()); writeRef(out,v.uniformElementSizes()); writeRef(out,v.attributeNames()); writeRef(out,v.attributeLocations()); writeRef(out,v.attributeTypes()); writeRef(out,v.stageInputNames()); writeRef(out,v.stageInputLocations()); writeRef(out,v.stageInputTypes()); writeRef(out,v.stageInputInterpolation()); writeRef(out,v.stageOutputNames()); writeRef(out,v.stageOutputLocations()); writeRef(out,v.stageOutputTypes()); writeRef(out,v.stageOutputInterpolation()); out.writeInt(v.pushConstantBytes()); out.writeBoolean(v.pushConstantKnown()); out.writeLong(v.fingerprint()); writeRef(out,v.uniformBlockNames()); writeRef(out,v.uniformBlockSizes()); return; }
        if (value instanceof SemanticColorTarget v) { out.writeByte(33); writeString(out, v.format()); out.writeInt(v.writeMask()); writeString(out, v.blend()); return; }
        if (value instanceof SemanticPipelineFacts v) { out.writeByte(34); writeString(out, v.location()); writeString(out, v.vertexShader()); writeString(out, v.fragmentShader()); writeString(out, v.topology()); out.writeBoolean(v.cull()); writeString(out, v.polygonMode()); writeString(out, v.depthTest()); out.writeBoolean(v.depthWrite()); out.writeInt(Float.floatToRawIntBits(v.depthBiasScale())); out.writeInt(Float.floatToRawIntBits(v.depthBiasConstant())); writeRef(out,v.colorTargets()); writeString(out, v.frontFace()); writeString(out, v.stencil()); out.writeInt(v.sampleCount()); out.writeBoolean(v.alphaToCoverage()); out.writeBoolean(v.sampleShading()); out.writeBoolean(v.rasterStateKnown()); return; }
        if (value instanceof SemanticPipelineBindingFacts v) { out.writeByte(35); writeRef(out,v.pipeline()); writeRef(out,v.shaderInterface()); writeRef(out,v.stageInterface()); writeString(out, v.vertexSource()); writeString(out, v.fragmentSource()); return; }
        if (value instanceof SemanticSourceWitness v) { out.writeByte(36); out.writeLong(v.eventCount()); out.writeLong(v.drawCount()); out.writeLong(v.attachmentCount()); out.writeLong(v.digest()); return; }
        if (value instanceof SemanticViewState v) { out.writeByte(37); out.writeInt(v.layout().ordinal()); writeRef(out,v.viewMatrix()); writeRef(out,v.projectionMatrix()); writeRef(out,v.viewProjectionMatrix()); out.writeInt(v.depthConvention().ordinal()); out.writeInt(v.framebufferOrigin().ordinal()); out.writeDouble(v.cameraX()); out.writeDouble(v.cameraY()); out.writeDouble(v.cameraZ()); out.writeInt(Float.floatToRawIntBits(v.xRot())); out.writeInt(Float.floatToRawIntBits(v.yRot())); out.writeInt(Float.floatToRawIntBits(v.depthFar())); return; }
        if (value instanceof SemanticEnvironmentState v) { out.writeByte(38); writeString(out, v.fogType()); out.writeInt(Float.floatToRawIntBits(v.red())); out.writeInt(Float.floatToRawIntBits(v.green())); out.writeInt(Float.floatToRawIntBits(v.blue())); out.writeInt(Float.floatToRawIntBits(v.alpha())); out.writeInt(Float.floatToRawIntBits(v.environmentalStart())); out.writeInt(Float.floatToRawIntBits(v.environmentalEnd())); out.writeInt(Float.floatToRawIntBits(v.renderDistanceStart())); out.writeInt(Float.floatToRawIntBits(v.renderDistanceEnd())); out.writeInt(Float.floatToRawIntBits(v.skyEnd())); out.writeInt(Float.floatToRawIntBits(v.cloudEnd())); return; }
        if (value instanceof SemanticCopyFacts v) { out.writeByte(39); writeRef(out,v.destination()); writeRef(out,v.sourceLease()); return; }
        if (value instanceof SemanticTextureCopyFacts v) { out.writeByte(40); out.writeLong(v.sourceResourceId()); out.writeLong(v.sourceGeneration()); out.writeLong(v.destinationResourceId()); out.writeLong(v.destinationGeneration()); out.writeInt(v.sourceMip()); out.writeInt(v.sourceLayer()); out.writeInt(v.sourceX()); out.writeInt(v.sourceY()); out.writeInt(v.width()); out.writeInt(v.height()); out.writeInt(v.destinationMip()); out.writeInt(v.destinationLayer()); out.writeInt(v.destinationX()); out.writeInt(v.destinationY()); writeRef(out,v.sourceLeases()); writeRef(out,v.sourceCoverage()); writeRef(out,v.sourceBufferRange()); writeRef(out,v.destinationBufferRange()); out.writeInt(v.direction().ordinal()); writeRef(out,v.sourceDescription()); writeRef(out,v.destinationDescription()); return; }
        throw new IOException("unsupported G2 package reference type: " + value.getClass().getName());
    }

    private static Object readRef(DataInputStream in) throws IOException {
        return switch (in.readUnsignedByte()) {
            case 0 -> null;
            case 1 -> readString(in);
            case 41 -> { int n=bounded(in.readInt(),MAX_REFS,"string array"); String[] v=new String[n]; for(int i=0;i<n;i++)v[i]=readString(in); yield v; }
            case 2 -> in.readLong();
            case 3 -> { long identity=in.readLong(); int n = bounded(in.readInt(), MAX_PAYLOAD, "lease payload"); ByteBuffer b = ByteBuffer.allocate(n); for (int i=0;i<n;i++) b.put(in.readByte()); b.flip(); yield NativeReadLease.owned(b, n, identity); }
            case 4 -> { int n=bounded(in.readInt(), SemanticEventArena.MAX_EVENTS, "long array"); long[] v=new long[n]; for(int i=0;i<n;i++)v[i]=in.readLong(); yield v; }
            case 5 -> { int n=bounded(in.readInt(), SemanticEventArena.MAX_EVENTS, "int array"); int[] v=new int[n]; for(int i=0;i<n;i++)v[i]=in.readInt(); yield v; }
            case 25 -> { int n=bounded(in.readInt(), SemanticEventArena.MAX_EVENTS, "float array"); float[] v=new float[n]; for(int i=0;i<n;i++)v[i]=Float.intBitsToFloat(in.readInt()); yield v; }
            case 6 -> { int n=bounded(in.readInt(), MAX_REFS, "lease array"); NativeReadLease[] v=new NativeReadLease[n]; for(int i=0;i<n;i++)v[i]=(NativeReadLease)readRef(in); yield v; }
            case 26 -> readOwnedRanges(in);
            case 27 -> readVertexAttributes(in);
            case 28 -> readTextureCoverage(in);
            case 42 -> readColorTargets(in);
            case 29 -> readEnumValues(in, SemanticLoadOp.values(), "load op");
            case 30 -> readEnumValues(in, SemanticStoreOp.values(), "store op");
            case 7 -> new SemanticBufferRange(in.readLong(),in.readLong(),in.readLong(),in.readLong());
            case 8 -> new SemanticOwnedRange((SemanticBufferRange)readRef(in),(NativeReadLease)readRef(in));
            case 9 -> new SemanticOwnedRangeSet((SemanticBufferRange)readRef(in),(SemanticOwnedRange[])readRef(in));
            case 10 -> new SemanticOwnershipBinding((SemanticBufferRange)readRef(in),(SemanticOwnershipSnapshot)readRef(in));
            case 11 -> new SemanticOwnershipSnapshot(in.readLong(),in.readLong(),(SemanticOwnedRange[])readRef(in));
            case 12 -> new SemanticVertexBinding((SemanticBufferRange)readRef(in),(SemanticOwnershipSnapshot)readRef(in),in.readInt(),in.readInt(),in.readInt(),in.readInt(),(SemanticVertexAttribute[])readRef(in));
            case 13 -> new SemanticVertexAttribute(readString(in),in.readInt(),readString(in));
            case 14 -> new SemanticTextureDescription(in.readInt(),readString(in),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),readString(in),readString(in));
            case 15 -> new SemanticTextureInput(in.readLong(),in.readLong(),in.readLong(),(NativeReadLease[])readRef(in),(SemanticTextureCoverage[])readRef(in),in.readBoolean(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt());
            case 16 -> new SemanticTextureCoverage(in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt());
            case 17 -> new SemanticMultiDrawPayload((long[])readRef(in),(int[])readRef(in),(int[])readRef(in));
            case 18 -> new SemanticDeferredUniform(in.readLong(),in.readLong(),in.readLong());
            case 19 -> new SemanticScissorFacts(in.readBoolean(),in.readInt(),in.readInt(),in.readInt(),in.readInt());
            case 20 -> new SemanticAttachmentFacts(in.readLong(),in.readLong(),in.readBoolean(),in.readLong(),in.readLong(),in.readLong(),in.readLong());
            case 43 -> new SemanticContentWitness(in.readLong(), in.readLong(), in.readLong());
            case 21 -> new SemanticTextureWriteFacts(in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt());
            case 22 -> new SemanticRenderPassClearValues((float[])readRef(in),in.readDouble(),in.readBoolean());
            case 23 -> new SemanticRenderPassFacts(in.readInt(),in.readInt(),in.readInt(),in.readInt(),(long[])readRef(in),in.readLong(),(long[])readRef(in),in.readLong(),in.readBoolean(),in.readBoolean(),in.readBoolean(),(SemanticLoadOp[])readRef(in),(SemanticStoreOp[])readRef(in),SemanticLoadOp.values()[in.readInt()],SemanticStoreOp.values()[in.readInt()],(long[])readRef(in),(int[])readRef(in),(int[])readRef(in),in.readInt(),in.readInt());
            case 24 -> new SemanticShaderSourceFacts(readString(in),readString(in),readString(in),readString(in),readString(in));
            case 31 -> new SemanticStageInterfaceFacts((String[])readRef(in),(String[])readRef(in),(int[])readRef(in),(int[])readRef(in));
            case 32 -> new SemanticShaderInterface((String[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(String[])readRef(in),(int[])readRef(in),(int[])readRef(in),(String[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),(String[])readRef(in),(int[])readRef(in),(int[])readRef(in),(int[])readRef(in),in.readInt(),in.readBoolean(),in.readLong(),(String[])readRef(in),(int[])readRef(in));
            case 33 -> new SemanticColorTarget(readString(in),in.readInt(),readString(in));
            case 34 -> new SemanticPipelineFacts(readString(in),readString(in),readString(in),readString(in),in.readBoolean(),readString(in),readString(in),in.readBoolean(),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),(SemanticColorTarget[])readRef(in),readString(in),readString(in),in.readInt(),in.readBoolean(),in.readBoolean(),in.readBoolean());
            case 35 -> new SemanticPipelineBindingFacts((SemanticPipelineFacts)readRef(in),(SemanticShaderInterface)readRef(in),(SemanticStageInterfaceFacts)readRef(in),readString(in),readString(in));
            case 36 -> new SemanticSourceWitness(in.readLong(),in.readLong(),in.readLong(),in.readLong());
            case 37 -> new SemanticViewState(MatrixLayout.values()[in.readInt()],(float[])readRef(in),(float[])readRef(in),(float[])readRef(in),DepthConvention.values()[in.readInt()],FramebufferOrigin.values()[in.readInt()],in.readDouble(),in.readDouble(),in.readDouble(),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()));
            case 38 -> new SemanticEnvironmentState(readString(in),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()),Float.intBitsToFloat(in.readInt()));
            case 39 -> new SemanticCopyFacts((SemanticBufferRange)readRef(in),(NativeReadLease)readRef(in));
            case 40 -> new SemanticTextureCopyFacts(in.readLong(),in.readLong(),in.readLong(),in.readLong(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),in.readInt(),(NativeReadLease[])readRef(in),(SemanticTextureCoverage[])readRef(in),(SemanticBufferRange)readRef(in),(SemanticBufferRange)readRef(in),SemanticTextureCopyFacts.Direction.values()[in.readInt()],(SemanticTextureDescription)readRef(in),(SemanticTextureDescription)readRef(in));
            default -> throw new IOException("unknown G2 package reference tag");
        };
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        if (value == null) throw new IOException("null string fact");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) throw new IOException("string fact exceeds bounded UTF-8 contract");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = bounded(in.readInt(), MAX_STRING_BYTES, "UTF-8 string");
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw new IOException("truncated UTF-8 string");
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("malformed UTF-8 string", invalid);
        }
    }

    private static SemanticOwnedRange[] readOwnedRanges(DataInputStream in) throws IOException { int n=bounded(in.readInt(),MAX_REFS,"owned range array"); SemanticOwnedRange[] v=new SemanticOwnedRange[n]; for(int i=0;i<n;i++)v[i]=(SemanticOwnedRange)readRef(in); return v; }
    private static SemanticVertexAttribute[] readVertexAttributes(DataInputStream in) throws IOException { int n=bounded(in.readInt(),MAX_REFS,"vertex attribute array"); SemanticVertexAttribute[] v=new SemanticVertexAttribute[n]; for(int i=0;i<n;i++)v[i]=(SemanticVertexAttribute)readRef(in); return v; }
    private static SemanticTextureCoverage[] readTextureCoverage(DataInputStream in) throws IOException { int n=bounded(in.readInt(),MAX_REFS,"texture coverage array"); SemanticTextureCoverage[] v=new SemanticTextureCoverage[n]; for(int i=0;i<n;i++)v[i]=(SemanticTextureCoverage)readRef(in); return v; }
    private static SemanticColorTarget[] readColorTargets(DataInputStream in) throws IOException { int n=bounded(in.readInt(),MAX_REFS,"color target array"); SemanticColorTarget[] v=new SemanticColorTarget[n]; for(int i=0;i<n;i++)v[i]=(SemanticColorTarget)readRef(in); return v; }
    private static <E extends Enum<E>> E[] readEnumValues(DataInputStream in, E[] constants, String label) throws IOException { int n=bounded(in.readInt(),MAX_REFS,label+" array"); @SuppressWarnings("unchecked") E[] v=(E[])java.util.Arrays.copyOf(constants, n); for(int i=0;i<n;i++){int o=in.readInt(); if(o<0||o>=constants.length)throw new IOException("invalid "+label); v[i]=constants[o];} return v; }
    private record Event(SemanticEventType type,long a,long b,long c,long d,long e,long f,long g,Object ref0,Object ref1) {}
}
