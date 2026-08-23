package top.ceroxe.mcvulkanrt.semantic;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Comparator;

/** Allocation-light parameter digest shared by the package and the independent callback audit. */
final class SemanticEventFacts {
    private SemanticEventFacts() {
    }

    static long fingerprint(SemanticFramePackage.Kind kind, Object... values) {
        long result = SemanticFingerprint.add(SemanticFingerprint.begin(), kind.ordinal());
        for (Object value : values) result = add(result, value);
        return result;
    }

    static long fingerprint(SemanticFramePackage.Event event) {
        return fingerprint(event.kind(), event.values().toArray());
    }

    private static long add(long result, Object value) {
        if (value == null) return SemanticFingerprint.add(result, 0L);
        if (value instanceof BorrowedByteWindow window) return SemanticFingerprint.addBytes(result, window, true);
        if (value instanceof SemanticFramePackage.CapturedBytes bytes) {
            // CapturedBytes is the package-owned representation of the same
            // callback window observed independently above. Its slice/region,
            // cache key, and event ordinal are ownership metadata, not another
            // semantic parameter. Including them here makes the package-side
            // digest differ from the independent callback digest by design.
            try (BorrowedByteWindow window = bytes.openWindow()) {
                return SemanticFingerprint.addBytes(result, window, true);
            }
        }
        if (value instanceof SemanticResourceId id) return SemanticFingerprint.addResource(result, id);
        if (value instanceof SemanticContentSlice slice) return SemanticFingerprint.addContentSlice(result, slice);
        if (value instanceof SemanticBufferSlice slice) return SemanticFingerprint.addBufferSlice(result, slice);
        if (value instanceof SemanticTextureRegion region) return SemanticFingerprint.addTextureRegion(result, region);
        if (value instanceof SemanticResourceDescriptor descriptor) return SemanticFingerprint.addDescriptor(result, descriptor);
        if (value instanceof PipelineState pipeline) return SemanticFingerprint.addPipeline(result, pipeline);
        if (value instanceof RenderPassState pass) return SemanticFingerprint.addPass(result, pass);
        if (value instanceof SemanticDrawPacket packet) return addDrawPacket(result, packet);
        if (value instanceof SemanticMultiDrawPacket packet) {
            result = SemanticFingerprint.add(result, packet.draws().size());
            for (SemanticDrawPacket draw : packet.draws()) result = addDrawPacket(result, draw);
            return result;
        }
        if (value instanceof SemanticIndirectDrawPacket packet) {
            result = addDrawPacket(result, packet.state());
            result = SemanticFingerprint.addResource(result, packet.commandBuffer());
            result = SemanticFingerprint.add(result, packet.offset());
            result = SemanticFingerprint.add(result, packet.drawCount());
            result = SemanticFingerprint.add(result, packet.decodedDraws().size());
            for (SemanticDrawPacket draw : packet.decodedDraws()) result = addDrawPacket(result, draw);
            return result;
        }
        if (value instanceof String text) return SemanticFingerprint.addText(result, text);
        if (value instanceof Boolean bool) return SemanticFingerprint.addBoolean(result, bool);
        if (value instanceof Float number) return SemanticFingerprint.addFloat(result, number);
        if (value instanceof Double number) return SemanticFingerprint.addDouble(result, number);
        if (value instanceof Number number) return SemanticFingerprint.add(result, number.longValue());
        if (value instanceof Enum<?> enumValue) return SemanticFingerprint.add(result, enumValue.ordinal());
        if (value instanceof Optional<?> optional) {
            result = SemanticFingerprint.addBoolean(result, optional.isPresent());
            return optional.isPresent() ? add(result, optional.orElseThrow()) : result;
        }
        if (value instanceof List<?> list) {
            result = SemanticFingerprint.add(result, list.size());
            for (Object item : list) result = add(result, item);
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            result = SemanticFingerprint.add(result, map.size());
            // Map.copyOf and HashMap deliberately do not promise iteration order. Sort by a
            // recursive entry digest before folding so the independent audit is stable across
            // JVM processes while retaining the exact key/value facts.
            ArrayList<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
            entries.sort(Comparator.comparingLong(SemanticEventFacts::entryFingerprint));
            for (Map.Entry<?, ?> entry : entries) {
                result = add(add(result, entry.getKey()), entry.getValue());
            }
            return result;
        }
        return SemanticFingerprint.addObject(result, value);
    }

    private static long entryFingerprint(Map.Entry<?, ?> entry) {
        long result = SemanticFingerprint.begin();
        result = add(result, entry.getKey());
        return add(result, entry.getValue());
    }

    private static long addDrawPacket(long result, SemanticDrawPacket packet) {
        result = SemanticFingerprint.addPipeline(result, packet.pipeline());
        result = SemanticFingerprint.add(result, packet.vertexBindings().size());
        for (SemanticDrawPacket.VertexBinding binding : packet.vertexBindings()) {
            result = SemanticFingerprint.add(result, binding.slot());
            result = SemanticFingerprint.addResource(result, binding.resource());
            result = SemanticFingerprint.add(result, binding.offset());
            result = SemanticFingerprint.add(result, binding.length());
        }
        result = add(result, packet.indexBinding());
        result = add(result, packet.uniforms());
        result = add(result, packet.textures());
        result = add(result, packet.scissor());
        result = SemanticFingerprint.add(result, packet.baseVertex());
        result = SemanticFingerprint.add(result, packet.firstElement());
        result = SemanticFingerprint.add(result, packet.elementCount());
        result = SemanticFingerprint.add(result, packet.instanceCount());
        result = SemanticFingerprint.add(result, packet.firstInstance());
        result = SemanticFingerprint.addBoolean(result, packet.indexed());
        return SemanticFingerprint.addObject(result, packet.indexEncoding());
    }
}
