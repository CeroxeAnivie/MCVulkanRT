package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.List;

/**
 * Read-only startup audit for hook boundaries that are actually registered in the current build.
 *
 * <p>Deleted bridge targets are intentionally absent. Keeping obsolete targets here would turn
 * diagnostics into an architectural ghost: operators would investigate hooks the runtime no
 * longer owns instead of the exact CFR-derived boundaries that can affect current behavior.</p>
 */
public final class HookSignatureAudit {
    private static final List<TargetMethod> TARGETS = List.of(
            TargetMethod.of(
                    "Minecraft Vulkan logical device create boundary",
                    "com.mojang.blaze3d.vulkan.VulkanBackend",
                    "createDevice",
                    "org.lwjgl.vulkan.VkDevice",
                    "java.util.Collection",
                    "com.mojang.blaze3d.vulkan.VulkanPhysicalDevice",
                    "java.util.Set"
            ),
            TargetMethod.of(
                    "Minecraft Vulkan VMA create boundary",
                    "com.mojang.blaze3d.vulkan.VulkanBackend",
                    "createVma",
                    "long",
                    "org.lwjgl.vulkan.VkDevice"
            ),
            TargetMethod.of(
                    "client world engine transition",
                    "net.minecraft.client.Minecraft",
                    "updateLevelInEngines",
                    "void",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "boolean"
            ),
            TargetMethod.of(
                    "successful resource load completion",
                    "net.minecraft.client.Minecraft",
                    "onResourceLoadFinished",
                    "void",
                    "net.minecraft.client.GameLoadCookie"
            ),
            TargetMethod.of(
                    "client owner shutdown",
                    "net.minecraft.client.Minecraft",
                    "close",
                    "void"
            ),
            TargetMethod.of(
                    "Minecraft completed outer-frame timing boundary",
                    "net.minecraft.client.Minecraft",
                    "renderFrame",
                    "void",
                    "boolean"
            ),
            TargetMethod.of(
                    "Minecraft GUI diagnostics extraction boundary",
                    "net.minecraft.client.gui.Gui",
                    "extractRenderState",
                    "void",
                    "net.minecraft.client.DeltaTracker",
                    "boolean",
                    "boolean"
            ),
            TargetMethod.of(
                    "level extraction membership boundary",
                    "net.minecraft.client.renderer.extract.LevelExtractor",
                    "extract",
                    "void",
                    "net.minecraft.client.DeltaTracker",
                    "net.minecraft.client.Camera",
                    "float"
            ),
            TargetMethod.of(
                    "chunk tracking buffer flip",
                    "net.minecraft.client.multiplayer.ClientChunkCache",
                    "flipUpdateTrackingSets",
                    "void"
            ),
            TargetMethod.of(
                    "level extraction full terrain recovery",
                    "net.minecraft.client.renderer.extract.LevelExtractor",
                    "allChanged",
                    "void"
            ),
            TargetMethod.of(
                    "level extraction exact section recovery",
                    "net.minecraft.client.renderer.extract.LevelExtractor",
                    "setSectionDirty",
                    "void",
                    "int",
                    "int",
                    "int"
            ),
            TargetMethod.of(
                    "Minecraft block color generation",
                    "net.minecraft.client.Minecraft",
                    "getBlockColors",
                    "net.minecraft.client.color.block.BlockColors"
            ),
            TargetMethod.of(
                    "Minecraft model generation owner",
                    "net.minecraft.client.Minecraft",
                    "getModelManager",
                    "net.minecraft.client.resources.model.ModelManager"
            ),
            TargetMethod.of(
                    "Minecraft fluid model generation",
                    "net.minecraft.client.resources.model.ModelManager",
                    "getFluidStateModelSet",
                    "net.minecraft.client.renderer.block.FluidStateModelSet"
            )
    );

    private HookSignatureAudit() {
    }

    public static HookSignatureReport capture() {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader == null) {
            contextLoader = HookSignatureAudit.class.getClassLoader();
        }
        ClassLoader loader = contextLoader;
        return new HookSignatureReport(TARGETS.stream()
                .map(target -> target.audit(loader))
                .toList());
    }
}
