package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.List;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

/** Dependency-free contracts for the immutable vanilla/RT section oracle protocol. */
public final class SectionRenderTraceSelfTest {
    private SectionRenderTraceSelfTest() {
    }

    public static void main(String[] args) {
        deeplyOwnsQuadPayload();
        ignoresProducerQuadOrder();
        ignoresClockwiseVertexStartButNotWinding();
        reportsFirstVertexDifference();
        locatesFirstDifferenceByBlockFaceAndVertex();
        reportsNormalDifferenceAfterGeometryMatches();
        reportsUvColorAndLightmapDifferences();
        comparesKnownLayerAndIgnoresUnknownLayer();
        ignoresUnavailableSemanticFields();
        rejectsCrossSectionAndRevisionComparisons();
        exposesRtMeshInFixedPointCoordinates();
        truncatesShadeExactlyLikeVanillaArgb();
        canonicalizesRtLightmapWithoutAoBits();
        carriesRtTintShadeAndFluidSemantics();
        reportsFirstSemanticDifference();
        replaysSameSectionAcrossDynamicSnapshotsWithoutCrossPairing();
        distinguishesMaterialAndLightingOnlySnapshotChanges();
        roundTripsVersionedTraceTransport();
        readsLegacyV2TraceWithoutInventingOwnership();
        readsLegacyV3TraceWithoutInventingSemantics();
        replaysDynamicWorldEventsWithMonotonicVersions();
        rejectsPresentationBeforeTlasCatchesUp();
        writesAndReadsFailureArtifactsOutsideTheWorkspace();
    }

    private static void deeplyOwnsQuadPayload() {
        int[] positions = positions(0);
        SectionRenderTrace.Quad quad = quad(positions, uvs(0), colors(1), lights(2));
        positions[0] = 99;
        require(quad.positions()[0] == 0, "quad must deeply own producer positions");
        int[] exposed = quad.positions();
        exposed[0] = 55;
        require(quad.positions()[0] == 0, "quad must not expose mutable positions");
    }

    private static void ignoresProducerQuadOrder() {
        SectionKey key = new SectionKey(3, 4, 5);
        SectionRenderTrace expected = trace(key, 7L, quad(positions(0), uvs(0), colors(1), lights(2)), quad(positions(8), uvs(8), colors(3), lights(4)));
        SectionRenderTrace actual = trace(key, 7L, quad(positions(8), uvs(8), colors(3), lights(4)), quad(positions(0), uvs(0), colors(1), lights(2)));
        require(SectionRenderTraceComparator.compare(expected, actual, SectionRenderTraceComparator.Policy.full()).matches(),
                "quad order must not alter a semantic comparison");
    }

    private static void ignoresClockwiseVertexStartButNotWinding() {
        SectionKey key = new SectionKey(3, 4, 5);
        SectionRenderTrace.Quad original = quad(positions(0), uvs(0),
                new int[]{10, 11, 12, 13}, new int[]{20, 21, 22, 23});
        SectionRenderTrace.Quad rotated = quad(
                rotateVertices(original.positions(), 1, 3),
                rotateVertices(original.uv0(), 1, 2),
                rotateVertices(original.colors(), 1, 1),
                rotateVertices(original.lightmaps(), 1, 1));
        require(SectionRenderTraceComparator.compare(
                trace(key, 7L, original), trace(key, 7L, rotated),
                SectionRenderTraceComparator.Policy.full()).matches(),
                "clockwise quad start vertex must not alter semantic parity");

        SectionRenderTrace.Quad reversed = quad(
                new int[]{0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0},
                uvs(0), colors(1), lights(2));
        require(!SectionRenderTraceComparator.compare(
                trace(key, 7L, original), trace(key, 7L, reversed),
                SectionRenderTraceComparator.Policy.geometryOnly()).matches(),
                "reversed winding must remain a geometry mismatch");
    }

    private static void reportsFirstVertexDifference() {
        SectionKey key = new SectionKey(3, 4, 5);
        int[] actualPositions = positions(0);
        actualPositions[7]++;
        SectionRenderTraceComparator.Result result = SectionRenderTraceComparator.compare(
                trace(key, 7L, quad(positions(0), uvs(0), colors(1), lights(2))),
                trace(key, 7L, quad(actualPositions, uvs(0), colors(1), lights(2))),
                SectionRenderTraceComparator.Policy.geometryOnly()
        );
        require(!result.matches(), "coordinate difference must fail geometry comparison");
        require("position[7]".equals(result.firstDifference().field()), "first differing vertex component must be reported");
        require(result.firstDifference().quadIndex() == 0, "first differing quad must be reported");
    }

    private static void locatesFirstDifferenceByBlockFaceAndVertex() {
        SectionKey key = new SectionKey(3, 4, 5);
        int sourceBlockIndex = SectionVoxelSnapshot.localBlockIndex(6, 7, 8);
        int[] actualPositions = positions(0);
        actualPositions[7]++;
        SectionRenderTrace.Quad expected = ownedQuad(
                positions(0), sourceBlockIndex, FaceDirection.POSITIVE_Z.ordinal()
        );
        SectionRenderTrace.Quad actual = ownedQuad(
                actualPositions, sourceBlockIndex, FaceDirection.POSITIVE_Z.ordinal()
        );
        SectionRenderTraceComparator.Difference difference = SectionRenderTraceComparator.compare(
                trace(key, 7L, expected), trace(key, 7L, actual),
                SectionRenderTraceComparator.Policy.geometryOnly()
        ).firstDifference();
        require(difference.blockX() == 6 && difference.blockY() == 7 && difference.blockZ() == 8,
                "first difference must retain exact section-local block ownership");
        require(difference.faceDirection() == FaceDirection.POSITIVE_Z.ordinal(),
                "first difference must retain logical face direction");
        require(difference.vertexIndex() == 2,
                "position component 7 must resolve to quad vertex 2");
    }

    private static void reportsNormalDifferenceAfterGeometryMatches() {
        SectionKey key = new SectionKey(3, 4, 5);
        int[] positions = positions(0);
        SectionRenderTraceComparator.Result result = SectionRenderTraceComparator.compare(
                trace(key, 7L, quadWithNormal(positions, 1)),
                trace(key, 7L, quadWithNormal(positions, 2)),
                SectionRenderTraceComparator.Policy.geometryOnly()
        );
        require(!result.matches() && "normalOct16".equals(result.firstDifference().field()),
                "normal disagreement after matching geometry must be explicit");
    }

    private static void reportsUvColorAndLightmapDifferences() {
        SectionKey key = new SectionKey(3, 4, 5);
        SectionRenderTrace expected = trace(key, 7L, quad(positions(0), uvs(0), colors(1), lights(2)));
        int[] changedUvs = uvs(0);
        changedUvs[3]++;
        SectionRenderTraceComparator.Result uv = SectionRenderTraceComparator.compare(
                expected, trace(key, 7L, quad(positions(0), changedUvs, colors(1), lights(2))),
                SectionRenderTraceComparator.Policy.full());
        require("uv0[3]".equals(uv.firstDifference().field()), "UV difference must retain component identity");

        int[] changedColors = colors(1);
        changedColors[0]++;
        SectionRenderTraceComparator.Result color = SectionRenderTraceComparator.compare(
                expected, trace(key, 7L, quad(positions(0), uvs(0), changedColors, lights(2))),
                SectionRenderTraceComparator.Policy.full());
        require("color[0]".equals(color.firstDifference().field()), "tint/color difference must retain vertex identity");

        int[] changedLights = lights(2);
        changedLights[2]++;
        SectionRenderTraceComparator.Result lightmap = SectionRenderTraceComparator.compare(
                expected, trace(key, 7L, quad(positions(0), uvs(0), colors(1), changedLights)),
                SectionRenderTraceComparator.Policy.full());
        require("lightmap[2]".equals(lightmap.firstDifference().field()), "lightmap difference must retain vertex identity");
    }

    private static void comparesKnownLayerAndIgnoresUnknownLayer() {
        SectionKey key = new SectionKey(3, 4, 5);
        SectionRenderTrace.Quad solid = quadWithLayer(0);
        SectionRenderTrace.Quad cutout = quadWithLayer(1);
        SectionRenderTrace.Quad unknown = quadWithLayer(SectionRenderTrace.UNKNOWN);
        SectionRenderTraceComparator.Result mismatch = SectionRenderTraceComparator.compare(
                trace(key, 7L, solid), trace(key, 7L, cutout), SectionRenderTraceComparator.Policy.full());
        require(!mismatch.matches() && "layer".equals(mismatch.firstDifference().field()),
                "known vanilla/RT layer mismatch must be explicit");
        require(SectionRenderTraceComparator.compare(
                trace(key, 7L, solid), trace(key, 7L, unknown), SectionRenderTraceComparator.Policy.full()).matches(),
                "unknown layer must remain a capability marker rather than a fake semantic value");
    }

    private static void ignoresUnavailableSemanticFields() {
        SectionKey key = new SectionKey(3, 4, 5);
        int[] unavailableUvs = new int[]{
                SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN,
                SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN
        };
        require(SectionRenderTraceComparator.compare(
                trace(key, 7L, quad(positions(0), unavailableUvs, colors(1), lights(2))),
                trace(key, 7L, quad(positions(0), uvs(42), colors(1), lights(2))),
                SectionRenderTraceComparator.Policy.full()).matches(),
                "unavailable source UVs must not be treated as a rendered value");
    }

    private static void rejectsCrossSectionAndRevisionComparisons() {
        SectionRenderTrace.Quad quad = quad(positions(0), uvs(0), colors(1), lights(2));
        SectionRenderTraceComparator.Result keyResult = SectionRenderTraceComparator.compare(
                trace(new SectionKey(0, 0, 0), 1L, quad),
                trace(new SectionKey(1, 0, 0), 1L, quad),
                SectionRenderTraceComparator.Policy.geometryOnly());
        require("sectionKey".equals(keyResult.firstDifference().field()), "cross-section traces must not be paired");
        SectionRenderTraceComparator.Result revisionResult = SectionRenderTraceComparator.compare(
                trace(new SectionKey(0, 0, 0), 1L, quad),
                trace(new SectionKey(0, 0, 0), 2L, quad),
                SectionRenderTraceComparator.Policy.geometryOnly());
        require("contentRevision".equals(revisionResult.firstDifference().field()), "cross-revision traces must not be paired");
    }

    private static void exposesRtMeshInFixedPointCoordinates() {
        SectionKey key = new SectionKey(7, 8, 9);
        SectionTriangleMesh mesh = new SectionTriangleMesh(
                key,
                new short[]{0, 0, 0, 1024, 0, 0, 1024, 1024, 0, 0, 1024, 0},
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{42}, new byte[]{0}, new byte[]{0}
        );
        SectionRenderTrace trace = SectionRenderTrace.rt(mesh, 11L);
        require(trace.key().equals(key) && trace.contentRevision() == 11L, "RT trace must retain section identity and revision");
        require(trace.quads().getFirst().positions()[3] == 1024, "RT trace must preserve fixed-point mesh coordinates");
    }

    private static void canonicalizesRtLightmapWithoutAoBits() {
        int packed = PackedVoxelLighting.packVertex(80, 240, 0.25F);
        require(SectionRenderTrace.canonicalLightCoords(packed) == (80 | (240 << 16)),
                "RT trace lightmap must use Vanilla UV2 coordinates without AO bits");
        int differentShade = PackedVoxelLighting.withShade(packed, 1.0F);
        require(SectionRenderTrace.canonicalLightCoords(differentShade)
                        == SectionRenderTrace.canonicalLightCoords(packed),
                "AO/cardinal shade must not corrupt canonical lightmap equality");
    }

    private static void truncatesShadeExactlyLikeVanillaArgb() {
        int downward = PackedVoxelLighting.packVertex(0, 0, 0.50F);
        require(PackedVoxelLighting.shadeByte(downward) == 127,
                "downward shade must truncate 255 * 0.5 exactly like Vanilla ARGB.scaleRGB");
        int replaced = PackedVoxelLighting.withShade(downward, 0.25F);
        require(PackedVoxelLighting.shadeByte(replaced) == 63,
                "withShade must use the same Vanilla truncation rule as packVertex");
    }

    private static void carriesRtTintShadeAndFluidSemantics() {
        int packedLighting = PackedVoxelLighting.packVertex(64, 192, 0.75F);
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE | SectionVoxelSnapshot.FLAG_LIQUID;
        SectionFace face = new SectionFace(
                1, 2, 3, FaceDirection.NEGATIVE_X, 91, 7,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366cc, 12, 4),
                0, liquidFlags, true,
                packedLighting, packedLighting, packedLighting, packedLighting
        ).withFluidHeights(0, 0, 200, 180)
                .withFluidFlow(31, -47)
                .withFluidTypeId(5)
                .withFluidOverlay(true);
        RtTextureCatalog.FaceTexture texture = new RtTextureCatalog.FaceTexture(
                17,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true, 2, false, true, RtTextureCatalog.RENDER_LAYER_TRANSLUCENT
        );
        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredState, ignoredDirection) -> texture,
                (ignoredState, ignoredDirection, ignoredAmount, ignoredFlow, ignoredOverlay) -> texture
        ).build(new SectionGeometrySnapshot(new SectionKey(4, 5, 6), List.of(face), 1, 1));
        SectionRenderTrace.Quad quad = SectionRenderTrace.rt(mesh, 9L).quads().getFirst();
        require(quad.tintIndex() == 2, "RT trace must preserve the resolved model tint index");
        require(quad.shadeFactors()[0] == PackedVoxelLighting.shadeByte(packedLighting),
                "RT trace must split AO/cardinal shade from final color");
        require(quad.mediumTypeId() == 5 && quad.mediumAmount() == 7,
                "RT trace must preserve fluid family and amount");
        require(quad.fluidFlowX() == 31 && quad.fluidFlowZ() == -47 && quad.fluidOverlay() == 1,
                "RT trace must preserve fluid flow and overlay selection");
        require(mesh.faceFluidHeight(0, 0) == 0 && mesh.faceFluidHeight(0, 1) == 0
                        && mesh.faceFluidHeight(0, 2) == 200 && mesh.faceFluidHeight(0, 3) == 180,
                "RT mesh must preserve each source fluid corner height");
        short[] packedPositions = mesh.vertexPositions();
        int[] emittedPositions = new int[12];
        for (int component = 0; component < emittedPositions.length; component++) {
            emittedPositions[component] = packedPositions[component];
        }
        int sourceBlockIndex = mesh.faceSourceBlockIndex(0);
        require(java.util.Arrays.equals(
                        quad.fluidHeights(),
                        SectionTraceSemantics.fluidHeights(emittedPositions, sourceBlockIndex)),
                "RT trace fluid heights must describe final emitted geometry");
    }

    private static void reportsFirstSemanticDifference() {
        SectionKey key = new SectionKey(3, 4, 5);
        int owner = SectionVoxelSnapshot.localBlockIndex(6, 7, 8);
        SectionRenderTrace.Quad baseline = semanticQuad(owner, 2, new int[]{200, 201, 202, 203},
                5, 7, 31, -47, 1, new int[]{0, 0, 200, 180});
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 3, baseline.shadeFactors(), 5, 7, 31, -47, 1, baseline.fluidHeights()),
                "tintIndex", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, new int[]{200, 201, 99, 203}, 5, 7, 31, -47, 1, baseline.fluidHeights()),
                "shadeFactor[2]", 2);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 6, 7, 31, -47, 1, baseline.fluidHeights()),
                "mediumTypeId", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 5, 8, 31, -47, 1, baseline.fluidHeights()),
                "mediumAmount", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 5, 7, 32, -47, 1, baseline.fluidHeights()),
                "fluidFlowX", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 5, 7, 31, -46, 1, baseline.fluidHeights()),
                "fluidFlowZ", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 5, 7, 31, -47, 0, baseline.fluidHeights()),
                "fluidOverlay", SectionRenderTrace.UNKNOWN);
        requireSemanticDifference(key, baseline,
                semanticQuad(owner, 2, baseline.shadeFactors(), 5, 7, 31, -47, 1, new int[]{0, 0, 199, 180}),
                "fluidHeight[2]", 2);
    }

    private static void requireSemanticDifference(
            SectionKey key,
            SectionRenderTrace.Quad expected,
            SectionRenderTrace.Quad actual,
            String field,
            int vertex
    ) {
        SectionRenderTraceComparator.Difference difference = SectionRenderTraceComparator.compare(
                trace(key, 7L, expected), trace(key, 7L, actual), SectionRenderTraceComparator.Policy.full()
        ).firstDifference();
        require(field.equals(difference.field()), "semantic mismatch must report " + field);
        require(difference.blockX() == 6 && difference.blockY() == 7 && difference.blockZ() == 8,
                "semantic mismatch must retain block ownership");
        require(difference.vertexIndex() == vertex, "semantic mismatch must retain vertex ownership");
    }

    private static void replaysSameSectionAcrossDynamicSnapshotsWithoutCrossPairing() {
        SectionKey key = new SectionKey(7, 8, 9);
        SectionVoxelSnapshot beforeDig = snapshot(key, 3, 0);
        SectionVoxelSnapshot afterDig = snapshot(key, 0, 0);
        SectionVoxelSnapshot afterFluidTick = snapshot(key, 0, 7);
        SectionRenderTraceCorrelation correlation = new SectionRenderTraceCorrelation(2);
        require(correlation.attach(beforeDig, trace(key, -1L, quad(positions(0), uvs(0), colors(1), lights(2)))).accepted(),
                "initial snapshot trace must attach");
        require(correlation.attach(afterDig, trace(key, -1L, quad(positions(4), uvs(0), colors(1), lights(2)))).accepted(),
                "digging snapshot trace must coexist with old in-flight work");
        require(correlation.take(afterDig).matched(), "newer geometry must retrieve only its own vanilla trace");
        require(correlation.take(beforeDig).matched(), "older in-flight geometry must retain its own vanilla trace");
        require(!correlation.take(afterFluidTick).matched(), "unobserved fluid tick must not borrow a previous trace");

        SectionRenderTraceCorrelation bounded = new SectionRenderTraceCorrelation(1);
        require(bounded.attach(beforeDig, trace(key, -1L, quad(positions(0), uvs(0), colors(1), lights(2)))).accepted(),
                "bounded correlation must accept its first snapshot");
        require(!bounded.attach(afterDig, trace(key, -1L, quad(positions(4), uvs(0), colors(1), lights(2)))).accepted(),
                "bounded correlation must drop instead of evicting an in-flight trace");
    }

    private static void distinguishesMaterialAndLightingOnlySnapshotChanges() {
        SectionKey key = new SectionKey(7, 8, 9);
        long base = SectionRenderTraceCorrelation.fingerprint(fullSnapshot(key, 0, 0, 0, 0));
        require(base != SectionRenderTraceCorrelation.fingerprint(fullSnapshot(key, 1, 0, 0, 0)),
                "fluid flow must be part of trace correlation");
        require(base != SectionRenderTraceCorrelation.fingerprint(fullSnapshot(key, 0, 1, 0, 0)),
                "block tint must be part of trace correlation");
        require(base != SectionRenderTraceCorrelation.fingerprint(fullSnapshot(key, 0, 0, 1, 0)),
                "emission must be part of trace correlation");
        require(base != SectionRenderTraceCorrelation.fingerprint(fullSnapshot(key, 0, 0, 0, 1)),
                "AO shade must be part of trace correlation");
    }

    private static void roundTripsVersionedTraceTransport() {
        SectionRenderTrace trace = trace(
                new SectionKey(-1, 8, 9),
                42L,
                ownedQuad(positions(0), SectionVoxelSnapshot.localBlockIndex(1, 2, 3),
                        FaceDirection.NEGATIVE_X.ordinal()),
                quad(positions(8), uvs(8), colors(3), lights(4))
        );
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            SectionRenderTraceCodec.write(trace, bytes);
            SectionRenderTrace decoded = SectionRenderTraceCodec.read(new ByteArrayInputStream(bytes.toByteArray()));
            require(SectionRenderTraceComparator.compare(trace, decoded, SectionRenderTraceComparator.Policy.full()).matches(),
                    "trace codec must preserve all comparable fields");
            require(decoded.quads().getFirst().sourceBlockIndex()
                            == SectionVoxelSnapshot.localBlockIndex(1, 2, 3)
                            && decoded.quads().getFirst().faceDirection() == FaceDirection.NEGATIVE_X.ordinal(),
                    "v4 trace codec must preserve block and face ownership");
            expectIoFailure(() -> SectionRenderTraceCodec.read(new ByteArrayInputStream(new byte[]{0, 1, 2, 3})),
                    "codec must reject a malformed magic header");
        } catch (IOException failure) {
            throw new AssertionError("trace codec failed", failure);
        }
    }

    private static void readsLegacyV2TraceWithoutInventingOwnership() {
        try {
            SectionKey key = new SectionKey(-2, 3, 4);
            SectionRenderTrace.Quad quad = quad(positions(0), uvs(0), colors(1), lights(2));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(0x4D435254);
            data.writeInt(2);
            data.writeByte(SectionRenderTrace.Source.VANILLA_COMPILED.ordinal());
            data.writeInt(key.x());
            data.writeInt(key.y());
            data.writeInt(key.z());
            data.writeLong(9L);
            data.writeInt(1);
            data.writeInt(quad.layer());
            data.writeInt(quad.voxelTypeId());
            data.writeInt(quad.textureId());
            data.writeInt(quad.materialFlags());
            writeInts(data, quad.positions());
            data.writeInt(quad.normalOct16());
            writeInts(data, quad.uv0());
            writeInts(data, quad.colors());
            writeInts(data, quad.lightmaps());
            data.flush();

            SectionRenderTrace decoded = SectionRenderTraceCodec.read(
                    new ByteArrayInputStream(bytes.toByteArray())
            );
            require(decoded.formatVersion() == SectionRenderTrace.FORMAT_VERSION,
                    "legacy v2 payload must upgrade to the current in-memory protocol");
            require(decoded.quads().getFirst().sourceBlockIndex() == SectionRenderTrace.UNKNOWN
                            && decoded.quads().getFirst().faceDirection() == SectionRenderTrace.UNKNOWN,
                    "legacy trace reader must not invent missing ownership facts");
        } catch (IOException failure) {
            throw new AssertionError("legacy v2 trace compatibility failed", failure);
        }
    }

    private static void readsLegacyV3TraceWithoutInventingSemantics() {
        try {
            SectionKey key = new SectionKey(-2, 3, 4);
            SectionRenderTrace.Quad quad = ownedQuad(
                    positions(0), SectionVoxelSnapshot.localBlockIndex(1, 2, 3),
                    FaceDirection.POSITIVE_Y.ordinal());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(0x4D435254);
            data.writeInt(3);
            data.writeByte(SectionRenderTrace.Source.VANILLA_COMPILED.ordinal());
            data.writeInt(key.x());
            data.writeInt(key.y());
            data.writeInt(key.z());
            data.writeLong(9L);
            data.writeInt(1);
            data.writeInt(quad.layer());
            data.writeInt(quad.voxelTypeId());
            data.writeInt(quad.textureId());
            data.writeInt(quad.materialFlags());
            writeInts(data, quad.positions());
            data.writeInt(quad.normalOct16());
            writeInts(data, quad.uv0());
            writeInts(data, quad.colors());
            writeInts(data, quad.lightmaps());
            data.writeInt(quad.sourceBlockIndex());
            data.writeInt(quad.faceDirection());
            data.flush();

            SectionRenderTrace.Quad decoded = SectionRenderTraceCodec.read(
                    new ByteArrayInputStream(bytes.toByteArray())).quads().getFirst();
            require(decoded.sourceBlockIndex() == quad.sourceBlockIndex()
                            && decoded.faceDirection() == quad.faceDirection(),
                    "legacy v3 payload must preserve its owner fields");
            require(decoded.tintIndex() == SectionRenderTrace.UNKNOWN
                            && decoded.mediumAmount() == SectionRenderTrace.UNKNOWN
                            && java.util.Arrays.stream(decoded.shadeFactors())
                            .allMatch(value -> value == SectionRenderTrace.UNKNOWN),
                    "legacy v3 payload must not invent v4 semantic facts");
        } catch (IOException failure) {
            throw new AssertionError("legacy v3 trace compatibility failed", failure);
        }
    }

    private static void replaysDynamicWorldEventsWithMonotonicVersions() {
        SectionKey key = new SectionKey(0, 4, 0);
        SectionOracleReplay replay = new SectionOracleReplay();
        long revision = 1L;
        long tlas = 1L;
        for (SectionOracleReplay.EventKind kind : SectionOracleReplay.EventKind.values()) {
            boolean changed = kind != SectionOracleReplay.EventKind.WAIT_STABLE
                    && kind != SectionOracleReplay.EventKind.CAMERA_ENTER_MEDIUM
                    && kind != SectionOracleReplay.EventKind.CAMERA_EXIT_MEDIUM;
            if (kind == SectionOracleReplay.EventKind.LOAD) changed = true;
            if (changed && kind != SectionOracleReplay.EventKind.LOAD) revision++;
            SectionRenderTrace trace = trace(key, revision, quad(positions((int) revision), uvs(0), colors(1), lights(2)));
            SectionOracleReplay.Result result = replay.apply(new SectionOracleReplay.Event(
                    kind,
                    List.of(new SectionOracleReplay.SectionUpdate(key, changed, revision, revision, tlas, trace, trace)),
                    tlas++,
                    true
            ));
            require(result.accepted(), "dynamic replay must accept " + kind + ": " + result.reason());
        }
        SectionRenderTrace stale = trace(key, revision - 1L, quad(positions(0), uvs(0), colors(1), lights(2)));
        SectionOracleReplay.Result staleResult = replay.apply(new SectionOracleReplay.Event(
                SectionOracleReplay.EventKind.DIG,
                List.of(new SectionOracleReplay.SectionUpdate(key, true, revision - 1L, revision, stale, stale)),
                tlas,
                true
        ));
        require(!staleResult.accepted() && "contentRevisionRegressed".equals(staleResult.reason()),
                "stale rebuild must be rejected before it can publish");
    }

    private static void writesAndReadsFailureArtifactsOutsideTheWorkspace() {
        try {
            Path directory = Files.createTempDirectory("mcvulkanrt-section-oracle-");
            try {
                SectionKey key = new SectionKey(1, 2, 3);
                SectionRenderTrace vanilla = trace(key, 4L, quad(positions(0), uvs(0), colors(1), lights(2)));
                SectionRenderTrace rt = trace(key, 4L, quad(positions(1), uvs(0), colors(1), lights(2)));
                SectionRenderTraceComparator.Difference difference = SectionRenderTraceComparator.compare(
                        vanilla, rt, SectionRenderTraceComparator.Policy.geometryOnly()).firstDifference();
                SectionVoxelSnapshot snapshot = snapshot(key, 42, 0);
                SectionTraceFailureArtifactWriter.Artifact artifact = SectionTraceFailureArtifactWriter.write(
                        directory, snapshot, vanilla, rt, difference);
                require(Files.isRegularFile(artifact.vanillaTrace()) && Files.isRegularFile(artifact.rtTrace()),
                        "failure artifact must include both replay traces");
                require(Files.isRegularFile(artifact.snapshot()), "opt-in failure artifact must include the replay snapshot");
                try (var input = Files.newInputStream(artifact.rtTrace())) {
                    require(SectionRenderTraceCodec.read(input).key().equals(key), "artifact trace must remain decodable");
                }
                try (var input = Files.newInputStream(artifact.snapshot())) {
                    require(SectionVoxelSnapshotCodec.read(input).voxelTypeIdAt(0, 0, 0) == 42,
                            "artifact snapshot must remain decodable");
                }
                String report = Files.readString(artifact.differenceReport());
                require(report.contains("block=") && report.contains("faceDirection=")
                                && report.contains("vertex="),
                        "failure report must expose block, face, and vertex localization fields");
            } finally {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException failure) {
                            throw new AssertionError("failed to clean oracle artifact", failure);
                        }
                    });
                }
            }
        } catch (IOException failure) {
            throw new AssertionError("oracle artifact test failed", failure);
        }
    }

    private static void rejectsPresentationBeforeTlasCatchesUp() {
        SectionKey key = new SectionKey(2, 3, 4);
        SectionRenderTrace trace = trace(key, 5L, quad(positions(0), uvs(0), colors(1), lights(2)));
        SectionOracleReplay replay = new SectionOracleReplay();
        SectionOracleReplay.Result result = replay.apply(new SectionOracleReplay.Event(
                SectionOracleReplay.EventKind.LOAD,
                List.of(new SectionOracleReplay.SectionUpdate(key, true, 5L, 50L, 5L, trace, trace)),
                4L,
                true
        ));
        require(!result.accepted() && "presentationTlasMissingContent".equals(result.reason()),
                "presentation must not expose a section before its BLAS reaches the TLAS generation");
        SectionOracleReplay.Result retry = replay.apply(new SectionOracleReplay.Event(
                SectionOracleReplay.EventKind.LOAD,
                List.of(new SectionOracleReplay.SectionUpdate(key, true, 5L, 50L, 5L, trace, trace)),
                5L,
                true
        ));
        require(retry.accepted(), "rejected presentation must not partially publish replay state");
    }

    private static SectionRenderTrace trace(SectionKey key, long revision, SectionRenderTrace.Quad... quads) {
        return new SectionRenderTrace(SectionRenderTrace.FORMAT_VERSION, SectionRenderTrace.Source.VANILLA_COMPILED,
                key, revision, List.of(quads));
    }

    private static SectionRenderTrace.Quad quad(int[] positions, int[] uvs, int[] colors, int[] lights) {
        return new SectionRenderTrace.Quad(0, 12, 3, 0, positions, uvs, colors, lights);
    }

    private static SectionRenderTrace.Quad quadWithNormal(int[] positions, int normal) {
        return new SectionRenderTrace.Quad(0, 12, 3, 0, positions, normal, uvs(0), colors(1), lights(2));
    }

    private static SectionRenderTrace.Quad quadWithLayer(int layer) {
        return new SectionRenderTrace.Quad(
                layer, 12, 3, 0, positions(0), uvs(0), colors(1), lights(2)
        );
    }

    private static SectionRenderTrace.Quad ownedQuad(
            int[] positions,
            int sourceBlockIndex,
            int faceDirection
    ) {
        return new SectionRenderTrace.Quad(
                0, 12, 3, 0, positions, SectionTraceNormal.fromFixedPositions(positions),
                uvs(0), colors(1), lights(2), sourceBlockIndex, faceDirection
        );
    }

    private static SectionRenderTrace.Quad semanticQuad(
            int sourceBlockIndex,
            int tintIndex,
            int[] shadeFactors,
            int mediumTypeId,
            int mediumAmount,
            int fluidFlowX,
            int fluidFlowZ,
            int fluidOverlay,
            int[] fluidHeights
    ) {
        return new SectionRenderTrace.Quad(
                2, 12, 3, SectionVoxelSnapshot.FLAG_LIQUID,
                positions(0), SectionTraceNormal.fromFixedPositions(positions(0)),
                uvs(0), colors(1), lights(2), sourceBlockIndex, FaceDirection.POSITIVE_Z.ordinal(),
                tintIndex, shadeFactors, mediumTypeId, mediumAmount, fluidFlowX, fluidFlowZ,
                fluidOverlay, fluidHeights
        );
    }

    private static void writeInts(DataOutputStream output, int[] values) throws IOException {
        for (int value : values) {
            output.writeInt(value);
        }
    }

    private static int[] positions(int base) {
        return new int[]{base, 0, 0, base + 1, 0, 0, base + 1, 1, 0, base, 1, 0};
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int voxelTypeId, int mediumAmount) {
        int[] blockStates = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        blockStates[0] = voxelTypeId;
        fluids[0] = (byte) mediumAmount;
        return new SectionVoxelSnapshot(key, blockStates, fluids, voxelTypeId == 0 && mediumAmount == 0, mediumAmount > 0);
    }

    private static SectionVoxelSnapshot fullSnapshot(
            SectionKey key,
            int flow,
            int tint,
            int emission,
            int shade
    ) {
        int size = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] blockStates = new int[size];
        int[] fluidBlockStates = new int[size];
        int[] fluidTypes = new int[size];
        byte[] amounts = new byte[size];
        byte[] flowX = new byte[size];
        byte[] flowZ = new byte[size];
        int[] mapColors = new int[size];
        int[] tint0 = new int[size];
        int[] tint1 = new int[size];
        int[] tint2 = new int[size];
        int[] tint3 = new int[size];
        int[] fluidMapColors = new int[size];
        byte[] emissions = new byte[size];
        byte[] flags = new byte[size];
        byte[] shades = new byte[size];
        flowX[0] = (byte) flow;
        tint0[0] = tint;
        emissions[0] = (byte) emission;
        shades[0] = (byte) shade;
        return new SectionVoxelSnapshot(
                key, blockStates, fluidBlockStates, fluidTypes, amounts, flowX, flowZ,
                mapColors, tint0, tint1, tint2, tint3, fluidMapColors, emissions, flags, shades,
                true, false, null
        );
    }

    private static int[] uvs(int base) {
        return new int[]{base, 0, base + 1, 0, base + 1, 1, base, 1};
    }

    private static int[] colors(int value) {
        return new int[]{value, value, value, value};
    }

    private static int[] lights(int value) {
        return new int[]{value, value, value, value};
    }

    private static int[] rotateVertices(int[] values, int rotation, int stride) {
        int[] rotated = new int[values.length];
        for (int vertex = 0; vertex < 4; vertex++) {
            int source = (vertex + rotation) & 3;
            System.arraycopy(values, source * stride, rotated, vertex * stride, stride);
        }
        return rotated;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectIoFailure(IoOperation operation, String message) {
        try {
            operation.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    @FunctionalInterface
    private interface IoOperation {
        void run() throws IOException;
    }
}
