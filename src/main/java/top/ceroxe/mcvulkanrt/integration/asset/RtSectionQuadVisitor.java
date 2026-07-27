package top.ceroxe.mcvulkanrt.integration.asset;

@FunctionalInterface
interface RtSectionQuadVisitor {
    void visit(RtResolvedQuad quad, int blockX, int blockY, int blockZ, int lightX, int lightY, int lightZ);
}
