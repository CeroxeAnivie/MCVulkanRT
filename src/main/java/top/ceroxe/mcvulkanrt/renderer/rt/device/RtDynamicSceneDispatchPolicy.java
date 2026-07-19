package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;

/** Pure admission rules for dispatching a dynamic scene against a bound world TLAS. */
final class RtDynamicSceneDispatchPolicy {
    private RtDynamicSceneDispatchPolicy() {
    }

    static boolean canDispatch(
            boolean hasBoundWorldScene,
            boolean hasBoundDynamicLane,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        return RtSceneReadiness.READY_REASON.equals(blockReason(
                hasBoundWorldScene,
                hasBoundDynamicLane,
                targetGenerationHasTlasGeometry,
                boundRevisionCurrent,
                boundStructureCurrent
        ));
    }

    static String blockReason(
            boolean hasBoundWorldScene,
            boolean hasBoundDynamicLane,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        if (hasBoundWorldScene && targetGenerationHasTlasGeometry) {
            if (!hasBoundDynamicLane) {
                return "worldTlasDynamicStructureRevisionNotBound";
            }
            if (boundRevisionCurrent) {
                return RtSceneReadiness.READY_REASON;
            }
            return boundStructureCurrent
                    ? "worldTlasDynamicTransformRevisionNotBound"
                    : "worldTlasDynamicStructureRevisionNotBound";
        }
        if (hasBoundWorldScene && !targetGenerationHasTlasGeometry) {
            if (!hasBoundDynamicLane || boundRevisionCurrent) {
                return RtSceneReadiness.READY_REASON;
            }
            return "dynamicClearRevisionNotBound";
        }
        if (hasBoundWorldScene && boundRevisionCurrent) {
            return RtSceneReadiness.READY_REASON;
        }
        return boundStructureCurrent
                ? "worldTlasDynamicTransformRevisionNotBound"
                : "worldTlasDynamicStructureRevisionNotBound";
    }
}
