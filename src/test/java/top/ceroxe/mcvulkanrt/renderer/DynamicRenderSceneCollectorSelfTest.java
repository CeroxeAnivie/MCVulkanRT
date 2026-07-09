package top.ceroxe.mcvulkanrt.renderer;

public final class DynamicRenderSceneCollectorSelfTest {
    private static final int STRESS_FRAMES = intProperty("mcvulkanrt.dynamicCollector.stressFrames", 4096);
    private static final int FACTS_PER_FRAME = intProperty("mcvulkanrt.dynamicCollector.factsPerFrame", 384);

    private DynamicRenderSceneCollectorSelfTest() {
    }

    public static void main(String[] args) {
        coalescesRepeatedMinecraftFactsByStableId();
        emitsExplicitPositiveRevisionClearScene();
        frameScopedCollectionClearsRetainedDynamicContent();
        clipsToGpuCapacityAndKeepsNearestFacts();
        rejectsInvalidLimits();
        sustainsHighPressureMcLikeFactChurn();
        System.out.println("DynamicRenderSceneCollectorSelfTest passed: stressFrames=" + STRESS_FRAMES
                + ", factsPerFrame=" + FACTS_PER_FRAME);
    }

    private static void coalescesRepeatedMinecraftFactsByStableId() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(1L, 0.0D, 64.0D, 0.0D);

        collector.submitPrimitive(primitive(7L, 2.0D, 64.0D, -3.0D, 0xFFFF0000, "old-entity"));
        collector.submitPrimitive(primitive(7L, 4.0D, 65.0D, -5.0D, 0xFF00FF00, "new-entity"));
        collector.submitParticle(particle(9L, 0.5D, 64.2D, -1.0D, 0xAAFFFFFF));
        collector.submitBeam(beam(11L, -1.0D, 64.0D, -4.0D, 1.0D, 70.0D, -4.0D, 0xFFFFAA00));
        collector.submitCelestialBody(sun(1.0F));
        collector.submitLight(light(13L, 0.0D, 68.0D, 0.0D));

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.revision() == 1L, "first collected scene should use revision 1");
        require(scene.primitives().size() == 1, "same entity id should be coalesced");
        require(scene.primitives().get(0).x() == 4.0D, "latest entity payload should win");
        require(scene.particles().size() == 1, "particle should be present");
        require(scene.beams().size() == 1, "beam should be present");
        require(scene.celestialBodies().size() == 1, "celestial body should be present");
        require(scene.lights().size() == 1, "light should be present");
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()), "collector should drain once");
    }

    private static void emitsExplicitPositiveRevisionClearScene() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();

        collector.submitPrimitive(primitive(1L, 1.0D, 64.0D, -1.0D, 0xFFFFFFFF, "entity"));
        DynamicRenderScene first = collector.drain(frameState(2L, 0.0D, 64.0D, 0.0D));
        require(first.hasRenderContent(), "first scene should carry content before clear");

        collector.requestClear();
        DynamicRenderScene clear = collector.drain(frameState(3L, 0.0D, 64.0D, 0.0D));
        require(clear.revision() == first.revision() + 1L, "clear should advance revision");
        require(clear.hasSceneUpdate(), "clear scene should still be a dynamic update");
        require(!clear.hasRenderContent(), "clear scene must carry no render content");
        require(collector.lastDrainSummary().clear(), "clear should be visible in summary");
    }

    private static void frameScopedCollectionClearsRetainedDynamicContent() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(4L, 0.0D, 64.0D, 0.0D);

        collector.beginFrameCollection();
        collector.submitPrimitive(primitive(1L, 1.0D, 64.0D, -1.0D, 0xFFFFFFFF, "frame-entity"));
        collector.endFrameCollection();
        DynamicRenderScene content = collector.drain(frameState);
        require(content.hasRenderContent(), "frame-scoped content should drain normally");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        DynamicRenderScene clear = collector.drain(frameState);
        require(clear.revision() == content.revision() + 1L, "empty frame after content should advance revision");
        require(clear.hasSceneUpdate(), "empty frame after content should be an explicit scene update");
        require(!clear.hasRenderContent(), "empty frame after content must clear retained dynamic objects");
        require(collector.lastDrainSummary().clear(), "frame-scoped empty drain should be summarized as clear");

        collector.beginFrameCollection();
        collector.endFrameCollection();
        require(collector.drain(frameState).equals(DynamicRenderScene.empty()),
                "consecutive empty frame should not spam clear revisions");
    }

    private static void clipsToGpuCapacityAndKeepsNearestFacts() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        RendererFrameState frameState = frameState(5L, 0.0D, 64.0D, 0.0D);

        for (int index = 0; index < DynamicRenderScene.MAX_GPU_PRIMITIVES + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitPrimitive(primitive(index, distance, 64.0D, 0.0D, 0xFF0000FF, "entity-" + index));
        }
        for (int index = 0; index < DynamicRenderScene.MAX_GPU_PARTICLES + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitParticle(particle(index, 0.0D, 64.0D, distance, 0x88FFFFFF));
        }
        for (int index = 0; index < DynamicRenderScene.MAX_GPU_BEAMS + 8; index++) {
            double distance = index < 8 ? 500.0D + index : index - 8.0D;
            collector.submitBeam(beam(index, distance, 64.0D, 0.0D, distance, 70.0D, 0.0D, 0xFFFFAA00));
        }

        DynamicRenderScene scene = collector.drain(frameState);
        require(scene.primitives().size() == DynamicRenderScene.MAX_GPU_PRIMITIVES,
                "primitive count should be clipped to SSBO capacity");
        require(scene.particles().size() == DynamicRenderScene.MAX_GPU_PARTICLES,
                "particle count should be clipped to SSBO capacity");
        require(scene.beams().size() == DynamicRenderScene.MAX_GPU_BEAMS,
                "beam count should be clipped to SSBO capacity");
        require(scene.primitives().stream().noneMatch(primitive -> primitive.x() >= 500.0D),
                "far primitive overflow should be clipped before near MC-visible objects");
        require(scene.particles().stream().noneMatch(particle -> particle.z() >= 500.0D),
                "far particle overflow should be clipped before near MC-visible particles");
        require(scene.beams().stream().noneMatch(beam -> beam.startX() >= 500.0D),
                "far beam overflow should be clipped before near MC-visible beams");
        require(collector.lastDrainSummary().droppedPrimitives() == 8, "summary should report dropped primitives");
        require(collector.lastDrainSummary().droppedParticles() == 8, "summary should report dropped particles");
        require(collector.lastDrainSummary().droppedBeams() == 8, "summary should report dropped beams");
    }

    private static void rejectsInvalidLimits() {
        RuntimeException invalid = expectFailure(() -> new DynamicRenderSceneCollector.Limits(0, 1, 1, 1, 1));
        require(invalid.getMessage().contains("maxPrimitives"), "invalid limits should name the bad field");
    }

    private static void sustainsHighPressureMcLikeFactChurn() {
        DynamicRenderSceneCollector collector = new DynamicRenderSceneCollector();
        long lastRevision = 0L;
        long totalDropped = 0L;
        for (int frame = 0; frame < STRESS_FRAMES; frame++) {
            RendererFrameState frameState = frameState(
                    1000L + frame,
                    Math.sin(frame * 0.031D) * 24.0D,
                    65.0D + Math.cos(frame * 0.017D) * 2.0D,
                    Math.cos(frame * 0.029D) * 24.0D
            );
            for (int index = 0; index < FACTS_PER_FRAME; index++) {
                long stableId = (frame * 31L + index) & 0x3FFL;
                double phase = frame * 0.013D + index * 0.071D;
                double x = Math.sin(phase) * 96.0D;
                double y = 62.0D + (index % 16);
                double z = Math.cos(phase) * 96.0D;
                int color = rgba8((index * 37) & 0xFF, (index * 67) & 0xFF, (index * 97) & 0xFF, 0xFF);

                switch (index & 3) {
                    case 0 -> collector.submitPrimitive(primitive(stableId, x, y, z, color, "entity-or-drop"));
                    case 1 -> collector.submitParticle(particle(stableId, x, y, z, color));
                    case 2 -> collector.submitBeam(beam(stableId, x, y, z, x, y + 6.0D, z, color));
                    default -> collector.submitLight(light(stableId, x, y, z));
                }
            }
            collector.submitCelestialBody((frame & 1) == 0 ? sun(1.0F) : moon(0.35F));

            DynamicRenderScene scene = collector.drain(frameState);
            require(scene.hasRenderContent(), "stress frame should produce dynamic content");
            require(scene.revision() > lastRevision, "stress revisions must monotonically advance");
            require(scene.primitives().size() <= DynamicRenderScene.MAX_GPU_PRIMITIVES,
                    "stress primitives must respect GPU capacity");
            require(scene.particles().size() <= DynamicRenderScene.MAX_GPU_PARTICLES,
                    "stress particles must respect GPU capacity");
            require(scene.beams().size() <= DynamicRenderScene.MAX_GPU_BEAMS,
                    "stress beams must respect GPU capacity");
            require(scene.celestialBodies().size() <= DynamicRenderScene.MAX_GPU_CELESTIAL_BODIES,
                    "stress celestial bodies must respect GPU capacity");
            totalDropped += collector.lastDrainSummary().droppedElements();
            lastRevision = scene.revision();

            if ((frame & 511) == 511) {
                collector.requestClear();
                DynamicRenderScene clear = collector.drain(frameState);
                require(clear.hasSceneUpdate() && !clear.hasRenderContent(),
                        "periodic stress clear should produce positive-revision empty scene");
                lastRevision = clear.revision();
            }
        }
        require(totalDropped > 0L, "stress should overflow capacity so clipping is actually exercised");
    }

    private static DynamicRenderScene.DynamicPrimitive primitive(
            long id,
            double x,
            double y,
            double z,
            int rgba8,
            String debugName
    ) {
        return new DynamicRenderScene.DynamicPrimitive(
                id,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                x,
                y,
                z,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                rgba8,
                0,
                0x00F000F0,
                true,
                debugName
        );
    }

    private static DynamicRenderScene.BillboardParticle particle(long id, double x, double y, double z, int rgba8) {
        return new DynamicRenderScene.BillboardParticle(
                id,
                DynamicRenderScene.ParticleKind.CUTOUT_BILLBOARD,
                x,
                y,
                z,
                0.25F,
                rgba8,
                0,
                0x00F000F0,
                0.5F
        );
    }

    private static DynamicRenderScene.Beam beam(
            long id,
            double startX,
            double startY,
            double startZ,
            double endX,
            double endY,
            double endZ,
            int rgba8
    ) {
        return new DynamicRenderScene.Beam(
                id,
                DynamicRenderScene.BeamKind.BEACON,
                startX,
                startY,
                startZ,
                endX,
                endY,
                endZ,
                0.08F,
                rgba8,
                0,
                true
        );
    }

    private static DynamicRenderScene.CelestialBody sun(float brightness) {
        return new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.SUN,
                0.0F,
                1.0F,
                0.0F,
                0.08F,
                0xFFFFEEAA,
                0,
                brightness
        );
    }

    private static DynamicRenderScene.CelestialBody moon(float brightness) {
        return new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.MOON,
                0.0F,
                -1.0F,
                0.0F,
                0.06F,
                0xFFCCCCFF,
                0,
                brightness
        );
    }

    private static DynamicRenderScene.SceneLight light(long id, double x, double y, double z) {
        return new DynamicRenderScene.SceneLight(
                id,
                DynamicRenderScene.LightKind.ENTITY_EMISSION,
                x,
                y,
                z,
                0.0F,
                -1.0F,
                0.0F,
                8.0F,
                1.0F,
                0xFFFFFF,
                true
        );
    }

    private static RendererFrameState frameState(long sequence, double cameraX, double cameraY, double cameraZ) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                cameraX,
                cameraY,
                cameraZ,
                15.0F,
                180.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure did not occur");
    }

    private static int intProperty(String name, int defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
