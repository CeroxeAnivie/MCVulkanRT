package top.ceroxe.mcvulkanrt.integration.asset;

interface RtSectionQuadVisitor {
    void visit(RtResolvedQuad quad, int blockX, int blockY, int blockZ, RtQuadShading shading);

    void visitFluid(RtFluidQuad quad);
}
