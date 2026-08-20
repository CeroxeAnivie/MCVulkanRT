package top.ceroxe.mcvulkanrt.renderer;

import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.RayTracingShaderGroup;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderStage;

/**
 * Explicit, content-keyed RT shader-pack provider.
 *
 * <p>A pack is a set of complete SPIR-V ray-generation, miss and hit modules supplied by the
 * backend owner.  Captured raster GLSL is used only as a content key for selecting the pack
 * entry; it is never treated as an RT module.  This is the same separation used by the reference
 * shader-pack implementations, expressed through the public Java API.</p>
 */
public final class RendererApiRtShaderPack implements RendererApiRtShaderProvider {
    private final String identity;
    private final Map<SpirvProgramKey, ResolvedPipeline> entries;

    public RendererApiRtShaderPack(String identity,
            Map<SpirvProgramKey, ResolvedPipeline> entries) {
        if (identity == null || identity.isBlank()) throw new IllegalArgumentException("shader-pack identity is blank");
        this.identity = identity;
        this.entries = Map.copyOf(Objects.requireNonNull(entries, "entries"));
        if (this.entries.isEmpty()) throw new IllegalArgumentException("shader pack has no pipeline entries");
        this.entries.values().forEach(value ->
                RendererApiRtReflectionGate.require(value.pipeline(), value.layout()));
        requireSharedPipeline(this.entries);
    }

    /** Creates a stable pack identity from the manifest bytes and ordered module identities. */
    public static String contentIdentity(byte[] manifest, Iterable<String> moduleIdentities) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(moduleIdentities, "moduleIdentities");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("MCVulkanRT/explicit-rt-pack/v1".getBytes(StandardCharsets.UTF_8));
            digest.update((byte)0);
            digest.update(manifest);
            ArrayList<String> modules = new ArrayList<>();
            moduleIdentities.forEach(value -> modules.add(Objects.requireNonNull(value, "module identity")));
            modules.sort(String::compareTo);
            for (String module : modules) {
                digest.update((byte)0);
                digest.update(module.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError("Java runtime has no SHA-256", failure);
        }
    }

    public String identity() {
        return identity;
    }

    public int size() {
        return entries.size();
    }

    private static void requireSharedPipeline(Map<SpirvProgramKey, ResolvedPipeline> entries) {
        ResolvedPipeline first = entries.values().iterator().next();
        long hitGroups = first.pipeline().shaderGroups().stream()
                .filter(group -> group.kind() != RayTracingShaderGroup.Kind.GENERAL).count();
        for (ResolvedPipeline value : entries.values()) {
            if (value.pipeline() != first.pipeline()
                    || !value.layout().entries().equals(first.layout().entries())
                    || !value.outputBinding().equals(first.outputBinding())
                    || !value.accelerationStructureBinding().equals(first.accelerationStructureBinding())
                    || !value.geometryBinding().equals(first.geometryBinding())) {
                throw new IllegalArgumentException("shader-pack entries must share one RT pipeline and geometry ABI");
            }
            if (value.shaderBindingTableRecordOffset() >= hitGroups) {
                throw new IllegalArgumentException("shader-pack entry selects a missing hit-group SBT record");
            }
        }
    }

    @Override
    public Optional<ResolvedPipeline> resolve(PipelineState capturedPipeline) {
        Objects.requireNonNull(capturedPipeline, "capturedPipeline");
        if (!capturedPipeline.shaders().executable()) return Optional.empty();
        return Optional.ofNullable(entries.get(SpirvProgramKey.from(capturedPipeline)));
    }

    /** Builder keeps pack registration deterministic and rejects duplicate content keys. */
    public static final class Builder {
        private final String identity;
        private final Map<SpirvProgramKey, ResolvedPipeline> entries = new LinkedHashMap<>();

        public Builder(String identity) {
            if (identity == null || identity.isBlank()) throw new IllegalArgumentException("shader-pack identity is blank");
            this.identity = identity;
        }

        public Builder add(PipelineState capturedPipeline, ResolvedPipeline resolved) {
            Objects.requireNonNull(capturedPipeline, "capturedPipeline");
            Objects.requireNonNull(resolved, "resolved");
            if (!capturedPipeline.shaders().executable()) {
                throw new IllegalArgumentException("shader-pack entry lacks captured executable source");
            }
            SpirvProgramKey key = SpirvProgramKey.from(capturedPipeline);
            if (entries.putIfAbsent(key, resolved) != null) {
                throw new IllegalArgumentException("duplicate shader-pack content key: " + key);
            }
            return this;
        }

        /** Adds a manifest entry keyed by the canonical captured-program digest. */
        public Builder addKey(String sha256, ResolvedPipeline resolved) {
            Objects.requireNonNull(resolved, "resolved");
            SpirvProgramKey key = SpirvProgramKey.fromSha256(sha256);
            if (entries.putIfAbsent(key, resolved) != null) {
                throw new IllegalArgumentException("duplicate shader-pack content key: " + key);
            }
            return this;
        }

        public RendererApiRtShaderPack build() {
            if (entries.isEmpty()) throw new IllegalArgumentException("shader pack has no pipeline entries");
            List<Map.Entry<SpirvProgramKey, ResolvedPipeline>> ordered = new ArrayList<>(entries.entrySet());
            ordered.sort(Map.Entry.comparingByKey(Comparator.comparing(SpirvProgramKey::sha256)));
            ResolvedPipeline first = ordered.getFirst().getValue();
            BindingLayout layout = first.layout();
            ShaderModule raygen = null;
            ShaderModule miss = null;
            ArrayList<ShaderModule> modules = new ArrayList<>();
            ArrayList<RayTracingShaderGroup> groups = new ArrayList<>();
            IdentityHashMap<RayTracingPipelineState, Integer> hitOffsets = new IdentityHashMap<>();
            LinkedHashSet<RenderResourceId> moduleIds = new LinkedHashSet<>();
            LinkedHashMap<SpirvProgramKey, Integer> entryOffsets = new LinkedHashMap<>();
            int pushConstants = 0;
            int recursionDepth = 1;
            for (Map.Entry<SpirvProgramKey, ResolvedPipeline> entry : ordered) {
                ResolvedPipeline value = entry.getValue();
                if (!value.layout().entries().equals(layout.entries())
                        || !value.outputBinding().equals(first.outputBinding())
                        || !value.accelerationStructureBinding().equals(first.accelerationStructureBinding())
                        || !value.geometryBinding().equals(first.geometryBinding())) {
                    throw new IllegalArgumentException("shader-pack entries must share one reflected binding ABI");
                }
                RayTracingPipelineState source = value.pipeline();
                ShaderModule sourceRaygen = module(source, ShaderStage.RAY_GENERATION);
                ShaderModule sourceMiss = module(source, ShaderStage.RAY_MISS);
                if (raygen == null) {
                    raygen = sourceRaygen;
                    miss = sourceMiss;
                    modules.add(raygen);
                    modules.add(miss);
                    moduleIds.add(raygen.id());
                    moduleIds.add(miss.id());
                } else if (!sameModule(raygen, sourceRaygen) || !sameModule(miss, sourceMiss)) {
                    throw new IllegalArgumentException("shader-pack entries use different raygen or miss modules");
                }
                Integer offset = hitOffsets.get(source);
                if (offset == null) {
                    List<RayTracingShaderGroup> hitGroups = source.shaderGroups().stream()
                            .filter(group -> group.kind() != RayTracingShaderGroup.Kind.GENERAL).toList();
                    if (hitGroups.size() != 1) {
                        throw new IllegalArgumentException("each shader-pack entry must contain exactly one hit group");
                    }
                    RayTracingShaderGroup hit = hitGroups.getFirst();
                    offset = groups.size();
                    groups.add(hit);
                    hitOffsets.put(source, offset);
                    hit.closestHit().ifPresent(module -> {
                        if (moduleIds.add(module.id())) modules.add(module);
                    });
                    hit.anyHit().ifPresent(module -> {
                        if (moduleIds.add(module.id())) modules.add(module);
                    });
                }
                pushConstants = Math.max(pushConstants, source.program().pushConstantByteSize());
                recursionDepth = Math.max(recursionDepth, source.maxRecursionDepth());
                entryOffsets.put(entry.getKey(), offset);
            }
            if (raygen == null || miss == null || groups.isEmpty()) {
                throw new IllegalArgumentException("shader-pack lacks required raygen, miss, or hit groups");
            }
            ArrayList<RayTracingShaderGroup> allGroups = new ArrayList<>(2 + groups.size());
            allGroups.add(RayTracingShaderGroup.general(raygen));
            allGroups.add(RayTracingShaderGroup.general(miss));
            allGroups.addAll(groups);
            ShaderProgram program = new ShaderProgram(programId(identity), ResourceVersion.initial(),
                    ShaderProgram.Kind.RAY_TRACING, modules, layout, pushConstants);
            RayTracingPipelineState pipeline = new RayTracingPipelineState(program, allGroups, recursionDepth);
            LinkedHashMap<SpirvProgramKey, ResolvedPipeline> resolved = new LinkedHashMap<>();
            for (Map.Entry<SpirvProgramKey, ResolvedPipeline> entry : ordered) {
                ResolvedPipeline value = entry.getValue();
                resolved.put(entry.getKey(), new ResolvedPipeline(pipeline, layout,
                        value.outputBinding(), value.accelerationStructureBinding(), value.positionBinding(),
                        value.bufferBindings(), value.textureBindings(), value.perDrawBindings(),
                        value.geometryBinding(), entryOffsets.get(entry.getKey())));
            }
            return new RendererApiRtShaderPack(identity, resolved);
        }

        private static ShaderModule module(RayTracingPipelineState pipeline, ShaderStage stage) {
            return pipeline.program().modules().stream().filter(value -> value.stage() == stage).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("shader-pack entry lacks " + stage + " module"));
        }

        private static boolean sameModule(ShaderModule first, ShaderModule second) {
            if (first.stage() != second.stage() || first.entryPoint().equals(second.entryPoint()) == false
                    || first.reflection().bindings().equals(second.reflection().bindings()) == false
                    || first.reflection().pushConstantByteSize() != second.reflection().pushConstantByteSize()) {
                return false;
            }
            ByteBuffer left = first.spirv();
            ByteBuffer right = second.spirv();
            if (left.remaining() != right.remaining()) return false;
            while (left.hasRemaining()) if (left.get() != right.get()) return false;
            return true;
        }

        private static RenderResourceId programId(String identity) {
            long value = 0xcbf29ce484222325L;
            for (int index = 0; index < identity.length(); ++index) {
                value = (value ^ identity.charAt(index)) * 0x100000001b3L;
            }
            return new RenderResourceId(value & Long.MAX_VALUE);
        }
    }
}
