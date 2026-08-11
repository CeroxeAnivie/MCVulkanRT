package top.ceroxe.mcvulkanrt.integration.transientstate;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.integration.authority.RtTransientAuthorityBridgeSelfTest;

/** Host-only adversarial checks for the bounded, single-writer transient frame owner. */
public final class RtTransientFrameOwnerSelfTest {
    private RtTransientFrameOwnerSelfTest() {
    }

    public static void main(String[] args) throws InterruptedException {
        verifyLifecycleAndBudgets();
        verifyParticlePayload();
        verifyVanillaSmoothParticleLightDomain();
        verifyVanillaParticleScaleDomain();
        verifyMovingBlockFinalQuadTransaction();
        verifyMovingBlockFinalQuadHotPath();
        verifyOutlinePipelineIdentity();
        verifyDebugGizmoPayload();
        verifyDebugGizmoHotPath();
        verifyPayloadHotPath();
        verifyWrongThreadPrecedesPayloadValidation();
        verifyAtomicFirstWriterBinding();
        verifyEnvironmentCausalityBinding();
        RtTransientAuthorityBridgeSelfTest.assertBridge();
        System.out.println("G11_TRANSIENT_OWNER_PASS");
    }

    private static void verifyPayloadHotPath() {
        runPayloadFrames(4_096);
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        int frames = 100_000;
        for (int frame = 0; frame < frames; frame++) recordPayloadFrame(owner);
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - before;
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedPerFrame = allocated / frames;
        check(framesPerSecond >= 500_000L,
                "typed transient owner throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedPerFrame == 0L,
                "typed transient owner allocated on the frame path: " + allocatedPerFrame);
        check(!owner.snapshot().gateFailed() && owner.snapshot().framesPublished() == frames,
                "typed transient hot path failed or lost frames");
        owner.close();
    }

    private static void runPayloadFrames(int frames) {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        for (int frame = 0; frame < frames; frame++) recordPayloadFrame(owner);
        owner.close();
    }

    private static void recordPayloadFrame(RtTransientFrameOwner owner) {
        check(owner.beginFrame(), "typed transient performance frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.recordParticle(
                false, 1, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                0.25F, 0.0F, 1.0F, 0.0F, 1.0F,
                -1, 0x00F000F0
        );
        owner.endFrame();
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation)
                || !allocation.isThreadAllocatedMemorySupported()) return null;
        if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
        return allocation;
    }

    private static void verifyParticlePayload() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "particle payload frame was rejected");
        bindFrame(owner, 1L, 1L, 10.25D, 64.5D, -7.75D);
        owner.recordParticle(
                true, 0x13572468,
                1.0F, 2.0F, 3.0F,
                0.1F, 0.2F, 0.3F, 0.9F,
                0.5F, 0.125F, 0.25F, 0.5F, 0.75F,
                0x80402010, 0x00F000F0
        );
        owner.recordWeatherColumn(
                true, 7, -9, 60, 75,
                0.25F, -0.5F, 0x00A00070, 0.75F, 12
        );
        owner.recordWorldBorder(
                -100.0D, 100.0D, -80.0D, 80.0D, 0x80402010, 0.5D,
                192.0D, 128.0F, 0.25F
        );
        Matrix4f transform = new Matrix4f().translation(1.0F, 2.0F, 3.0F);
        owner.recordFire(
                transform, new org.joml.Matrix3f(),
                new Quaternionf(0.0F, 0.0F, 0.0F, 1.0F),
                0.75F, 1.8F, 0x00D00090
        );
        owner.recordLeash(
                transform,
                0.1D, 0.2D, 0.3D,
                1.0D, 2.0D, 3.0D,
                4.0D, 5.0D, 6.0D,
                3, 7, 11, 15, true
        );
        owner.recordShadowPiece(
                transform, 1.5F, 0.25F, 0.5F, 0.75F,
                -0.5D, 0.0D, -0.25D, 0.5D, 1.0D, 0.25D, 0.6F
        );
        owner.endFrame();
        RtParticleQuadSnapshot particle = owner.particleSnapshot(0);
        RtWeatherColumnSnapshot weather = owner.weatherSnapshot(0);
        RtWorldBorderSnapshot border = owner.worldBorderSnapshot();
        RtFirePayloadSnapshot fire = owner.fireSnapshot(0);
        RtLeashPayloadSnapshot leash = owner.leashSnapshot(0);
        RtShadowPayloadSnapshot shadow = owner.shadowSnapshot(0);
        RtTransientGateSnapshot gate = owner.snapshot();
        check(particle.cameraX() == 10.25D && particle.cameraY() == 64.5D
                        && particle.cameraZ() == -7.75D
                        && particle.translucent() && particle.spriteId() == 0x13572468
                        && particle.relativeX() == 1.0F && particle.relativeY() == 2.0F
                        && particle.relativeZ() == 3.0F && particle.rotationW() == 0.9F
                        && particle.scale() == 0.5F && particle.u0() == 0.125F
                        && particle.v1() == 0.75F && particle.argb() == 0x80402010
                        && particle.packedLight() == 0x00F000F0,
                "particle payload lost camera, layer, transform, UV, color, or light semantics");
        check(weather.snow() && weather.x() == 7 && weather.z() == -9
                        && weather.bottomY() == 60 && weather.topY() == 75
                        && weather.uOffset() == 0.25F && weather.vOffset() == -0.5F
                        && weather.packedLight() == 0x00A00070
                        && weather.intensity() == 0.75F && weather.radius() == 12,
                "weather payload lost kind, column bounds, animation UV, light, or frame metadata");
        check(border != null && border.minX() == -100.0D && border.maxX() == 100.0D
                        && border.minZ() == -80.0D && border.maxZ() == 80.0D
                        && border.tint() == 0x80402010 && border.alpha() == 0.5D
                        && border.renderDistance() == 192.0D && border.depthFar() == 128.0F
                        && border.textureOffset() == 0.25F,
                "world-border payload lost plane or appearance semantics");
        check(fire.transform()[12] == 1.0F && fire.transform()[13] == 2.0F
                        && fire.transform()[14] == 3.0F && fire.rotationW() == 1.0F
                        && fire.width() == 0.75F && fire.height() == 1.8F
                        && fire.packedLight() == 0x00D00090,
                "fire payload lost pose, billboard rotation, dimensions, or light");
        check(leash.offsetX() == 0.1D && leash.startY() == 2.0D && leash.endZ() == 6.0D
                        && leash.startBlockLight() == 3 && leash.endBlockLight() == 7
                        && leash.startSkyLight() == 11 && leash.endSkyLight() == 15 && leash.slack(),
                "leash payload lost curve endpoints, lighting, or slack semantics");
        check(shadow.radius() == 1.5F && shadow.relativeX() == 0.25F
                        && shadow.minX() == -0.5F && shadow.minY() == 0.0F
                        && shadow.maxX() == 0.5F && shadow.maxZ() == 0.25F
                        && shadow.alpha() == 0.6F,
                "shadow payload lost final bounds, transform, radius, or alpha");
        long expectedPayloadMask = (1L << RtTransientKind.PARTICLE_QUAD.ordinal())
                | (1L << RtTransientKind.WEATHER_COLUMN.ordinal())
                | (1L << RtTransientKind.WORLD_BORDER.ordinal())
                | (1L << RtTransientKind.ENTITY_FIRE.ordinal())
                | (1L << RtTransientKind.ENTITY_LEASH.ordinal())
                | (1L << RtTransientKind.ENTITY_SHADOW.ordinal());
        check(gate.currentCount(RtTransientKind.PARTICLE_QUAD) == 1L
                        && gate.currentCount(RtTransientKind.WEATHER_COLUMN) == 1L
                        && gate.currentCount(RtTransientKind.WORLD_BORDER) == 1L
                        && (gate.payloadKindMask() & expectedPayloadMask) == expectedPayloadMask
                        && gate.currentPayloadBytes() > 0L && gate.totalPayloadBytes() > 0L,
                "typed transient payloads were not paired with bounded publication evidence: " + gate);
        owner.close();
    }

    /**
     * Vanilla's final quad stream deliberately contains degenerate and sign-flipped scales.
     * Fade-in particles can publish zero through a clamped age curve, while overlay firework
     * particles publish a negative sine value during their first interpolation interval. The RT
     * capture boundary must preserve those final vertices' exact scale instead of inventing a
     * stricter domain than {@code QuadParticleRenderState.add} accepts.
     */
    private static void verifyVanillaParticleScaleDomain() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "vanilla particle-scale frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.recordParticle(
                false, 1, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                0.0F, 0.0F, 1.0F, 0.0F, 1.0F,
                -1, 0x00F000F0
        );
        owner.recordParticle(
                false, 1, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                -0.25F, 0.0F, 1.0F, 0.0F, 1.0F,
                -1, 0x00F000F0
        );
        owner.endFrame();
        RtTransientGateSnapshot snapshot = owner.snapshot();
        check(!snapshot.gateFailed()
                        && snapshot.currentCount(RtTransientKind.PARTICLE_QUAD) == 2L
                        && owner.particleSnapshot(0).scale() == 0.0F
                        && owner.particleSnapshot(1).scale() == -0.25F,
                "vanilla zero/negative final particle scales were rejected or changed");
        owner.close();
    }

    /**
     * Flame/glow/portal particles legally use LightCoordsUtil.addSmoothBlockEmission, whose
     * smoothPack ABI is distinct from the normal block/sky nibble packing. The capture boundary
     * must retain that exact value while still rejecting values outside either vanilla domain.
     */
    private static void verifyVanillaSmoothParticleLightDomain() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "smooth-light particle frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.recordParticle(
                false, 1, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                0.25F, 0.0F, 1.0F, 0.0F, 1.0F,
                -1, 0x000000B1
        );
        owner.endFrame();
        RtTransientGateSnapshot accepted = owner.snapshot();
        check(!accepted.gateFailed() && accepted.currentCount(RtTransientKind.PARTICLE_QUAD) == 1L
                        && owner.particleSnapshot(0).packedLight() == 0x000000B1,
                "vanilla smooth particle light 0xb1 was rejected or changed");
        owner.close();

        RtTransientFrameOwner invalid = new RtTransientFrameOwner();
        invalid.observeLevelTransition(1L);
        invalid.applyLevelTransition(1L, 1L, true);
        check(invalid.beginFrame(), "invalid-light particle frame was rejected before payload");
        bindFrame(invalid, 1L, 1L, 0.0D, 64.0D, 0.0D);
        invalid.recordParticle(
                false, 1, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                0.25F, 0.0F, 1.0F, 0.0F, 1.0F,
                -1, 0x01000001
        );
        invalid.endFrame();
        check(invalid.snapshot().gateFailed()
                        && invalid.snapshot().firstFailureSite()
                                == RtTransientFailureSite.PARTICLE_QUAD,
                "invalid particle light escaped the strict dual-ABI validator");
        invalid.close();
    }

    /**
     * Oracle for the exact value domain written by {@code VertexConsumer.putBakedQuad}: vertices
     * have already received transformed position, resolved AO/tint color, emission-adjusted light
     * and the active overlay. The owner must publish all of one block or none of it.
     */
    private static void verifyMovingBlockFinalQuadTransaction() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "moving-block frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        check(owner.beginMovingBlock(0x1234L, 0x5678L, 42),
                "moving-block final transaction was rejected");
        RtMovingBlockQuadScratch quad = movingBlockQuad(0.25F);
        check(owner.recordMovingBlockQuad(quad), "final moving-block quad was rejected");
        owner.endMovingBlock(true);
        owner.endFrame();

        RtMovingBlockPayloadSnapshot block = owner.movingBlockSnapshot(0);
        RtMovingBlockQuadSnapshot captured = owner.movingBlockQuadSnapshot(0);
        RtTransientGateSnapshot gate = owner.snapshot();
        check(block.blockPosition() == 0x1234L && block.seedPosition() == 0x5678L
                        && block.blockStateId() == 42 && block.firstQuad() == 0
                        && block.quadCount() == 1,
                "moving-block identity or final-quad range was not committed atomically");
        check(captured.positions()[0] == 0.25F && captured.positions()[11] == 11.25F
                        && captured.normal()[2] == 1.0F && captured.uvs()[7] == 0.875F
                        && captured.colors()[3] == 0x80402010 && captured.lights()[2] == 0x00D00090
                        && captured.spriteId() == 17 && captured.layer() == 2
                        && captured.direction() == 5 && captured.overlay() == 0x000A000B,
                "moving-block final vertex semantics diverged from the vanilla output oracle");
        check(!gate.gateFailed() && gate.currentCount(RtTransientKind.MOVING_BLOCK) == 1L
                        && (gate.payloadKindMask()
                        & (1L << RtTransientKind.MOVING_BLOCK.ordinal())) != 0L,
                "moving-block final transaction did not publish one typed owner record");
        owner.close();

        RtTransientFrameOwner rolledBack = new RtTransientFrameOwner();
        rolledBack.observeLevelTransition(1L);
        rolledBack.applyLevelTransition(1L, 1L, true);
        check(rolledBack.beginFrame(), "rollback fixture frame was rejected");
        bindFrame(rolledBack, 1L, 1L, 0.0D, 64.0D, 0.0D);
        check(rolledBack.beginMovingBlock(1L, 2L, 3), "rollback fixture did not open");
        check(rolledBack.recordMovingBlockQuad(movingBlockQuad(1.0F)),
                "rollback fixture quad was rejected");
        rolledBack.endMovingBlock(false);
        rolledBack.endFrame();
        check(!rolledBack.snapshot().gateFailed()
                        && rolledBack.snapshot().currentCount(RtTransientKind.MOVING_BLOCK) == 0L
                        && (rolledBack.snapshot().payloadKindMask()
                        & (1L << RtTransientKind.MOVING_BLOCK.ordinal())) == 0L,
                "aborted moving-block transaction published a partial owner record");
        rolledBack.close();
    }

    private static void verifyMovingBlockFinalQuadHotPath() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        RtMovingBlockQuadScratch quad = movingBlockQuad(0.0F);
        recordMovingBlockFrame(owner, quad); // Allocate and initialize the bounded owner once.
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        int frames = 100_000;
        for (int frame = 0; frame < frames; frame++) recordMovingBlockFrame(owner, quad);
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - before;
        check(frames * 1_000_000_000L / elapsed >= 300_000L,
                "moving-block final payload throughput below gate");
        check(allocation == null || allocated / frames == 0L,
                "moving-block final payload allocated on the steady frame path");
        check(!owner.snapshot().gateFailed() && owner.snapshot().framesPublished() == frames + 1L,
                "moving-block final payload hot path failed or lost frames");
        owner.close();
    }

    private static void verifyOutlinePipelineIdentity() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "outline pipeline frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.recordBlockOutlineEdge(
                new Matrix4f().translation(1.0F, 2.0F, 3.0F),
                0.0D, 1.0D, 2.0D, 3.0D, 4.0D, 5.0D,
                0x80402010, 2.5F, RtOutlineRenderStyle.SECONDARY, true
        );
        owner.endFrame();
        RtOutlineEdgeSnapshot edge = owner.blockOutlineSnapshot(0);
        check(edge.x0() == 1.0F && edge.z1() == 8.0F
                        && edge.style() == RtOutlineRenderStyle.SECONDARY
                        && edge.afterTerrain(),
                "outline secondary pipeline or post-terrain phase was lost");
        owner.close();
    }

    private static void recordMovingBlockFrame(
            RtTransientFrameOwner owner, RtMovingBlockQuadScratch quad
    ) {
        check(owner.beginFrame(), "moving-block performance frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        check(owner.beginMovingBlock(11L, 12L, 13), "moving-block performance transaction rejected");
        check(owner.recordMovingBlockQuad(quad), "moving-block performance quad rejected");
        owner.endMovingBlock(true);
        owner.endFrame();
    }

    private static RtMovingBlockQuadScratch movingBlockQuad(float positionOffset) {
        RtMovingBlockQuadScratch quad = new RtMovingBlockQuadScratch();
        for (int vertex = 0; vertex < 4; vertex++) {
            int position = vertex * 3;
            quad.positions[position] = positionOffset + position;
            quad.positions[position + 1] = positionOffset + position + 1;
            quad.positions[position + 2] = positionOffset + position + 2;
            int uv = vertex * 2;
            quad.uvs[uv] = vertex * 0.125F;
            quad.uvs[uv + 1] = 0.5F + vertex * 0.125F;
            quad.colors[vertex] = vertex == 3 ? 0x80402010 : -1;
            quad.lights[vertex] = vertex == 2 ? 0x00D00090 : 0x00F000F0;
        }
        quad.normal[2] = 1.0F;
        quad.spriteId = 17;
        quad.layer = 2;
        quad.direction = 5;
        quad.overlay = 0x000A000B;
        return quad;
    }

    private static void verifyDebugGizmoPayload() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "debug gizmo payload frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        check(owner.beginDebugGizmo(
                RtDebugGizmoPrimitiveKind.LINE, false, true,
                0x80402010, 2.5F, false, 0.0D, 2, 0
        ), "debug line did not begin");
        check(owner.recordDebugGizmoVertex(1.0D, 2.0D, 3.0D)
                        && owner.recordDebugGizmoVertex(4.0D, 5.0D, 6.0D),
                "debug line vertices were rejected");
        owner.endDebugGizmo(true);
        int[] text = "A\uD83D\uDE80".codePoints().toArray();
        check(owner.beginDebugGizmo(
                RtDebugGizmoPrimitiveKind.TEXT, true, false,
                -1, 0.32F, true, 7.5D, 1, text.length
        ), "debug text did not begin");
        check(owner.recordDebugGizmoVertex(-1.0D, 64.0D, 9.0D),
                "debug text position was rejected");
        for (int codepoint : text) {
            check(owner.recordDebugGizmoCodepoint(codepoint),
                    "debug text codepoint was rejected");
        }
        owner.endDebugGizmo(true);
        owner.endFrame();

        RtDebugGizmoSnapshot line = owner.debugGizmoSnapshot(0);
        RtDebugGizmoSnapshot label = owner.debugGizmoSnapshot(1);
        RtTransientGateSnapshot gate = owner.snapshot();
        check(line.kind() == RtDebugGizmoPrimitiveKind.LINE
                        && !line.opaque() && line.onTop() && line.color() == 0x80402010
                        && line.scalar() == 2.5F && line.vertices().length == 6
                        && line.vertices()[5] == 6.0D,
                "debug line lost geometry/depth/appearance semantics");
        check(label.kind() == RtDebugGizmoPrimitiveKind.TEXT
                        && label.opaque() && !label.onTop()
                        && label.leftAdjustmentPresent() && label.leftAdjustment() == 7.5D
                        && java.util.Arrays.equals(label.codepoints(), text),
                "debug text lost position/style/codepoint semantics");
        check(gate.currentCount(RtTransientKind.DEBUG_GIZMO) == 2L
                        && (gate.payloadKindMask()
                        & (1L << RtTransientKind.DEBUG_GIZMO.ordinal())) != 0L,
                "debug gizmo payload did not publish typed evidence");
        owner.close();
    }

    private static void verifyDebugGizmoHotPath() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        recordDebugPoint(owner); // Allocate the debug-only storage once at its high-water mark.
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        int frames = 100_000;
        for (int frame = 0; frame < frames; frame++) recordDebugPoint(owner);
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - before;
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedPerFrame = allocated / frames;
        check(framesPerSecond >= 500_000L,
                "debug gizmo throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedPerFrame == 0L,
                "debug gizmo allocated on the steady frame path: " + allocatedPerFrame);
        check(!owner.snapshot().gateFailed()
                        && owner.snapshot().framesPublished() == frames + 1L,
                "debug gizmo hot path failed or lost frames");
        owner.close();
    }

    private static void recordDebugPoint(RtTransientFrameOwner owner) {
        check(owner.beginFrame(), "debug point frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        check(owner.beginDebugGizmo(
                RtDebugGizmoPrimitiveKind.POINT, true, false,
                -1, 1.0F, false, 0.0D, 1, 0
        ), "debug point did not begin");
        check(owner.recordDebugGizmoVertex(1.0D, 2.0D, 3.0D),
                "debug point vertex was rejected");
        owner.endDebugGizmo(true);
        owner.endFrame();
    }

    private static void verifyLifecycleAndBudgets() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        check(owner.beginFrame(), "active, converged owner rejected a frame");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.record(RtTransientKind.PARTICLE_QUAD, 10);
        owner.endFrame();
        RtTransientGateSnapshot first = owner.snapshot();
        check(first.framesPublished() == 1L && first.totalCount(RtTransientKind.PARTICLE_QUAD) == 10L,
                "published frame did not retain bounded aggregate evidence");

        check(owner.beginFrame(), "second frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.record(RtTransientKind.WORLD_BORDER, 2);
        owner.endFrame();
        RtTransientGateSnapshot overflow = owner.snapshot();
        check(overflow.gateFailed()
                        && overflow.firstFailureCode() == RtTransientFailureCode.BUDGET_OVERFLOW
                        && overflow.currentCount(RtTransientKind.WORLD_BORDER) == 1L
                        && overflow.overflowCount(RtTransientKind.WORLD_BORDER) == 1L,
                "budget overflow was not saturated and failed closed");

        check(owner.beginFrame(), "third frame was rejected");
        bindFrame(owner, 1L, 1L, 0.0D, 64.0D, 0.0D);
        owner.observeLevelTransition(2L);
        check(owner.snapshot().framesAborted() == 1L && !owner.snapshot().frameOpen(),
                "level transition did not abort the open frame");
        owner.applyLevelTransition(2L, 2L, false);
        check(!owner.beginFrame() && owner.snapshot().inactiveLevelSkips() == 1L,
                "inactive level admitted a transient frame");
        owner.close();
        check(owner.snapshot().closed() && !owner.beginFrame(), "closed owner admitted work");
    }

    private static void verifyEnvironmentCausalityBinding() {
        RtTransientFrameOwner exact = new RtTransientFrameOwner();
        exact.observeLevelTransition(1L);
        exact.applyLevelTransition(1L, 7L, true);
        check(exact.beginFrame(), "environment fixture frame was rejected");
        exact.beginFramePayload(10.25D, 64.5D, -7.75D);
        check(exact.bindFrameResourceGeneration(11L),
                "matching transient resource generation was rejected");
        check(exact.bindFrameEnvironment(31L, 7L, 10.25D, 64.5D, -7.75D),
                "matching transient environment was rejected");
        exact.endFrame();
        RtTransientGateSnapshot bound = exact.snapshot();
        check(bound.environmentRevision() == 31L && bound.environmentLevelEpoch() == 7L
                        && bound.resourceGeneration() == 11L
                        && !bound.gateFailed(),
                "transient environment identity was not published exactly");

        RtTransientFrameOwner mismatch = new RtTransientFrameOwner();
        mismatch.observeLevelTransition(1L);
        mismatch.applyLevelTransition(1L, 7L, true);
        check(mismatch.beginFrame(), "mismatch fixture frame was rejected");
        mismatch.beginFramePayload(10.25D, 64.5D, -7.75D);
        check(mismatch.bindFrameResourceGeneration(11L),
                "mismatch fixture resource generation was rejected");
        check(!mismatch.bindFrameEnvironment(31L, 7L, 10.25D, 64.5D, -7.5D)
                        && mismatch.snapshot().firstFailureCode()
                        == RtTransientFailureCode.ENVIRONMENT_CAUSALITY,
                "camera-mismatched transient frame did not fail closed");
    }

    private static void verifyWrongThreadPrecedesPayloadValidation() throws InterruptedException {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L); // Bind the main thread as the sole writer.
        Thread wrong = new Thread(() -> owner.record(null, -1), "transient-wrong-writer");
        wrong.start();
        wrong.join();
        RtTransientGateSnapshot snapshot = owner.snapshot();
        check(snapshot.firstFailureCode() == RtTransientFailureCode.WRONG_THREAD
                        && snapshot.firstFailureSite() == RtTransientFailureSite.OWNER_THREAD
                        && snapshot.wrongThreadAccesses() == 1L,
                "wrong writer mutated payload failure state before ownership rejection");
    }

    private static void verifyAtomicFirstWriterBinding() throws InterruptedException {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger returned = new AtomicInteger();
        Runnable contender = () -> {
            ready.countDown();
            await(start);
            if (owner.beginFrame()) returned.incrementAndGet();
        };
        Thread first = new Thread(contender, "transient-first-contender");
        Thread second = new Thread(contender, "transient-second-contender");
        first.start();
        second.start();
        ready.await();
        start.countDown();
        first.join();
        second.join();
        RtTransientGateSnapshot snapshot = owner.snapshot();
        check(returned.get() == 0
                        && snapshot.wrongThreadAccesses() == 1L
                        && snapshot.firstFailureCode() == RtTransientFailureCode.WRONG_THREAD
                        && snapshot.firstFailureSite() == RtTransientFailureSite.OWNER_THREAD,
                "first-writer race bound more than one owner or lost rejection evidence");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("contender interrupted", exception);
        }
    }

    private static void bindFrame(
            RtTransientFrameOwner owner,
            long environmentRevision,
            long levelEpoch,
            double cameraX,
            double cameraY,
            double cameraZ
    ) {
        owner.beginFramePayload(cameraX, cameraY, cameraZ);
        check(owner.bindFrameResourceGeneration(1L),
                "transient test resource generation was rejected");
        check(owner.bindFrameEnvironment(
                        environmentRevision, levelEpoch, cameraX, cameraY, cameraZ
                ),
                "transient test environment was rejected");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
