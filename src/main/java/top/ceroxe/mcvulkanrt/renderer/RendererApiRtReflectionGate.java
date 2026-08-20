package top.ceroxe.mcvulkanrt.renderer;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingLayout;
import top.ceroxe.rt.renderer.api.BindingLayoutEntry;
import top.ceroxe.rt.renderer.api.RayTracingPipelineState;
import top.ceroxe.rt.renderer.api.ShaderModule;
import top.ceroxe.rt.renderer.api.ShaderProgram;
import top.ceroxe.rt.renderer.api.ShaderStage;

/**
 * Fail-closed validation for an explicit RT shader pack.
 *
 * <p>The public API validates the shape of individual objects, but it cannot prove that a
 * provider's declared layout is the layout reflected by every SPIR-V module.  This gate performs
 * that cross-module check once at provider construction.  It is deliberately independent of
 * Minecraft names or material categories.</p>
 */
public final class RendererApiRtReflectionGate {
    private RendererApiRtReflectionGate() {
    }

    public static Report validate(RayTracingPipelineState pipeline, BindingLayout layout) {
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(layout, "layout");
        ShaderProgram program = pipeline.program();
        if (program.kind() != ShaderProgram.Kind.RAY_TRACING) {
            return Report.rejected("shader program is not a ray-tracing program");
        }
        List<ShaderModule> modules = program.modules();
        if (modules.isEmpty()) return Report.rejected("RT program has no shader modules");
        EnumSet<ShaderStage> stages = EnumSet.noneOf(ShaderStage.class);
        Map<BindingKey, BindingLayoutEntry> reflected = new HashMap<>();
        Map<BindingKey, Set<ShaderStage>> reflectedStages = new HashMap<>();
        int pushConstantSize = -1;
        for (ShaderModule module : modules) {
            if (!isRayTracingStage(module.stage())) {
                return Report.rejected("non-RT shader module is present: " + module.stage());
            }
            if (!stages.add(module.stage()) && module.stage() == ShaderStage.RAY_GENERATION) {
                return Report.rejected("RT program has multiple ray-generation modules");
            }
            int modulePushConstants = module.reflection().pushConstantByteSize();
            if (pushConstantSize < 0) pushConstantSize = modulePushConstants;
            if (pushConstantSize != modulePushConstants) {
                return Report.rejected("RT modules disagree on push-constant size");
            }
            for (BindingLayoutEntry entry : module.reflection().bindings()) {
                BindingLayoutEntry previous = reflected.putIfAbsent(entry.key(), entry);
                if (previous != null && (previous.type() != entry.type()
                        || previous.arrayCount() != entry.arrayCount()
                        || previous.dynamicOffset() != entry.dynamicOffset())) {
                    return Report.rejected("RT modules disagree on binding declaration: " + entry.key());
                }
                reflectedStages.computeIfAbsent(entry.key(), ignored -> EnumSet.noneOf(ShaderStage.class))
                        .add(module.stage());
            }
        }
        if (!stages.contains(ShaderStage.RAY_GENERATION)) {
            return Report.rejected("RT program has no ray-generation module");
        }
        if (!stages.contains(ShaderStage.RAY_MISS)) {
            return Report.rejected("RT program has no miss module");
        }
        if (!stages.contains(ShaderStage.RAY_CLOSEST_HIT)) {
            return Report.rejected("RT program has no closest-hit module");
        }
        if (program.pushConstantByteSize() != pushConstantSize) {
            return Report.rejected("program and reflected push-constant sizes differ");
        }
        Set<BindingKey> declared = new HashSet<>();
        for (BindingLayoutEntry entry : layout.entries()) {
            declared.add(entry.key());
            BindingLayoutEntry reflection = reflected.get(entry.key());
            if (reflection == null) return Report.rejected("declared binding is absent from SPIR-V: " + entry.key());
            if (reflection.type() != entry.type() || reflection.arrayCount() != entry.arrayCount()
                    || reflection.dynamicOffset() != entry.dynamicOffset()) {
                return Report.rejected("declared binding differs from SPIR-V: " + entry.key());
            }
            Set<ShaderStage> visible = entry.visibleStages();
            if (!visible.containsAll(reflectedStages.get(entry.key()))) {
                return Report.rejected("binding visibility is narrower than SPIR-V use: " + entry.key());
            }
        }
        if (!declared.equals(reflected.keySet())) {
            return Report.rejected("SPIR-V contains an undeclared binding");
        }
        return new Report(true, "complete RT SPIR-V reflection matches the declared layout");
    }

    public static void require(RayTracingPipelineState pipeline, BindingLayout layout) {
        Report report = validate(pipeline, layout);
        if (!report.accepted()) throw new IllegalArgumentException(report.detail());
    }

    private static boolean isRayTracingStage(ShaderStage stage) {
        return stage == ShaderStage.RAY_GENERATION || stage == ShaderStage.RAY_MISS
                || stage == ShaderStage.RAY_CLOSEST_HIT || stage == ShaderStage.RAY_ANY_HIT
                || stage == ShaderStage.RAY_INTERSECTION || stage == ShaderStage.CALLABLE;
    }

    public record Report(boolean accepted, String detail) {
        public Report {
            if (detail == null || detail.isBlank()) throw new IllegalArgumentException("reflection detail is blank");
        }

        private static Report rejected(String detail) {
            return new Report(false, detail);
        }
    }
}
