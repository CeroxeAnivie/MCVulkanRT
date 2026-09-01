package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import top.ceroxe.mcvulkanrt.semantic.MatrixLayout;
import top.ceroxe.mcvulkanrt.semantic.NativeReadLease;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticAttachmentFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticColorTarget;
import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventArena;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventType;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderSourceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticStageInterfaceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexAttribute;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipSnapshot;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;

/** Package-only stage-6 admission gate. */
public final class G3FullDrawPackageAdmissionSelfTest {
    private G3FullDrawPackageAdmissionSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        SemanticFramePackage complete = packageValue(true);
        G3FullDrawPackageAdmission.Admission accepted = G3FullDrawPackageAdmission.admit(complete);
        require(accepted.accepted(), "complete G2 package was not admitted: " + accepted.rejection());
        require(accepted.draws().size() == 1, "stage-6 admission lost the physical draw");
        require(accepted.draws().get(0).build().orElseThrow().geometries().size() == 1,
                "stage-6 BLAS command does not carry exact draw geometry");
        require(accepted.ownedBytes() == 36L, "owned-byte budget did not account for the package lease");
        require(accepted.draws().get(0).draw().pipeline().shaders().interfaceContract().orElseThrow()
                        .vertexInputs().stream().anyMatch(variable -> "Position".equals(variable.name())
                                && variable.format() == top.ceroxe.mcvulkanrt.semantic.SemanticFormat.RGB32_FLOAT),
                "G2 shader reflection was dropped at the G3 projection boundary");
        require(accepted.draws().get(0).draw().pipeline().vertexBindings().get(0).layout().attributes().get(0).column() == 2,
                "vertex attribute location was not preserved from linked reflection");
        Path publication = Files.createTempFile("mcvulkanrt-g2-", ".package");
        try {
            top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication.publish(publication, complete);
            require(top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication.verify(publication, complete).valid(),
                    "clean consumer rejected the published G2 package");
            SemanticFramePackage decoded = top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication.readPackage(publication);
            require(decoded.packageId() == complete.packageId() && decoded.digest() == complete.digest()
                            && decoded.eventCount() == complete.eventCount() && decoded.oracleVerification().valid(),
                    "full G2 package round-trip changed its immutable contract");
            require(!top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication.verify(publication,
                    packageValue(false)).valid(), "publication attestation accepted a different package");
        } finally {
            Files.deleteIfExists(publication);
        }
        boolean incompletePublicationRejected = false;
        Path rejectedPublication = Files.createTempFile("mcvulkanrt-g2-rejected-", ".package");
        try {
            top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication.publish(
                    rejectedPublication,
                    SemanticFramePackage.rejected(10L, "fixture rejection"));
        } catch (IllegalArgumentException expected) {
            incompletePublicationRejected = true;
        } finally {
            Files.deleteIfExists(rejectedPublication);
        }
        require(incompletePublicationRejected, "incomplete package was publishable");
        G3GraphicsShaderTranslator.Translation translated = G3GraphicsShaderTranslator.translate(
                accepted.draws().get(0).draw().pipeline().shaders(),
                accepted.draws().get(0).draw().pipeline().shaders().interfaceContract().orElseThrow());
        require(translated.vertexSource().contains("#version 450"),
                "G3 graphics shader adapter did not produce Vulkan GLSL version 450");
        top.ceroxe.rt.renderer.api.GraphicsPipelineState graphics = G3GraphicsPipelineCompiler.compile(
                accepted.draws().get(0).draw().pipeline());
        require(graphics.vertexLayout().attributesByLocation().containsKey(2),
                "G3 graphics compiler did not preserve the linked vertex location");
        require(G3GraphicsCommandBuilder.build(accepted, accepted.draws().get(0)).size() >= 7,
                "G3 graphics command builder did not retain pass, pipeline, draw, and end boundaries");
        G3GraphicsPackageAdmission.Admission graphicsAdmission = G3GraphicsPackageAdmission.admit(complete,
                G3FullDrawPackageAdmission.DEFAULT_LIMITS,
                new RendererApiResourceTable(G3FullDrawPackageAdmission.DEFAULT_LIMITS.maxResources()));
        require(graphicsAdmission.accepted(), "complete G2 package was not admitted to graphics lane: "
                + graphicsAdmission.rejection());
        List<top.ceroxe.rt.renderer.api.RenderCommand> graphicsCommands = G3GraphicsCommandBuilder.build(graphicsAdmission);
        require(graphicsCommands.get(0) instanceof top.ceroxe.rt.renderer.api.BeginRenderPassCommand
                        && graphicsCommands.get(graphicsCommands.size() - 1)
                                instanceof top.ceroxe.rt.renderer.api.EndRenderPassCommand,
                "graphics package plan did not preserve one pass boundary");
        require(!RendererApiPackageProjection.resourceFacts(complete).isEmpty(),
                "resource metadata pass did not retain package declarations");

        SemanticFramePackage procedural = packageValue(false);
        RendererApiPackageProjection.Result proceduralProjection = RendererApiPackageProjection.project(procedural);
        require(proceduralProjection.frame().complete(),
                "a pipeline with no vertex inputs was incorrectly rejected during G3 projection");
        require(proceduralProjection.frame().draws().size() == 1
                        && proceduralProjection.frame().draws().get(0).vertexBuffers().isEmpty(),
                "procedural draw lost its zero-vertex binding fact");
        G3FullDrawPackageAdmission.Admission proceduralAdmission = G3FullDrawPackageAdmission.admit(procedural);
        require(!proceduralAdmission.accepted()
                        && proceduralAdmission.rejection().contains("no reflected Position"),
                "RT admission silently invented geometry for a procedural draw");

        SemanticFramePackage fan = packageValue(true, 1, "TRIANGLE_FAN");
        G3FullDrawPackageAdmission.Admission fanAdmission = G3FullDrawPackageAdmission.admit(fan);
        require(fanAdmission.accepted(), "deterministic triangle-fan expansion was not admitted: "
                + fanAdmission.rejection());
        require(fanAdmission.draws().get(0).geometry().key().topology()
                        == PipelineState.PrimitiveTopology.TRIANGLE_FAN
                        && fanAdmission.draws().get(0).geometry().derivedIndex().isPresent()
                        && fanAdmission.draws().get(0).geometry().geometry().indices().orElseThrow().equals(
                                fanAdmission.draws().get(0).geometry().derivedIndex().orElseThrow().slice())
                        && fanAdmission.draws().get(0).geometry().geometry().indexCount() == 3,
                "triangle-fan expansion lost topology or derived index facts");

        SemanticFramePackage quadTail = packageValue(true, 1, "QUADS", 6);
        G3FullDrawPackageAdmission.Admission quadAdmission = G3FullDrawPackageAdmission.admit(quadTail);
        require(quadAdmission.accepted(), "incomplete trailing QUADS primitive was not bounded: "
                + quadAdmission.rejection());
        require(quadAdmission.draws().get(0).geometry().geometry().indexCount() == 6,
                "QUADS expansion did not consume only complete source primitives");

        G3FullDrawPackageAdmission.Admission bounded = G3FullDrawPackageAdmission.admit(complete,
                new G3FullDrawPackageAdmission.Limits(1, 1, 8, 8));
        require(!bounded.accepted() && bounded.rejection().contains("owned package bytes"),
                "owned-byte bound did not reject the package");

        G3FullDrawPackageAdmission.Admission rejected = G3FullDrawPackageAdmission.admit(
                SemanticFramePackage.rejected(9L, "fixture rejection"));
        require(!rejected.accepted() && rejected.draws().isEmpty(),
                "rejected G2 package crossed stage-6 admission");
        System.out.println("G3_FULL_DRAW_ADMISSION_OK draws=1 geometries=1 ownedBytes=36 rejected=true bounded=true");
    }

    static SemanticFramePackage packageValue(boolean position) {
        return packageValue(position, 1);
    }

    static SemanticFramePackage packageValue(boolean position, int drawCount) {
        return packageValue(position, drawCount, "TRIANGLES");
    }

    static SemanticFramePackage packageValue(boolean position, int drawCount, String topology) {
        return packageValue(position, drawCount, topology, 3);
    }

    static SemanticFramePackage packageValue(boolean position, int drawCount, String topology, int elementCount) {
        if (drawCount <= 0) throw new IllegalArgumentException("drawCount must be positive");
        if (topology == null || topology.isBlank()) throw new IllegalArgumentException("topology must be named");
        if (elementCount < 3) throw new IllegalArgumentException("elementCount must be at least three");
        int vertexBytes = Math.multiplyExact(elementCount, 12);
        ByteBuffer bytes = ByteBuffer.allocate(vertexBytes);
        NativeReadLease lease = NativeReadLease.owned(bytes, vertexBytes);
        SemanticOwnedRange owned = new SemanticOwnedRange(new SemanticBufferRange(7L, 0L, vertexBytes, 1L), lease);
        SemanticEventArena arena = new SemanticEventArena();
        top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription outputDescription =
                new top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription(24, "RGBA8_UNORM", 4,
                        1, 1, 1, 1, 1, "TEXTURE_2D", "COLOR");
        arena.append(SemanticEventType.TEXTURE_CREATE, 1L, 24L, 1L, 1L, outputDescription, null);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 1L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.TEXTURE_VIEW_CREATE, 2L, 1L, 0L, 1L, outputDescription, null);
        arena.append(SemanticEventType.WORLD_BEGIN, 1L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.BUFFER_CREATE, 7L, 32L, vertexBytes, 0L, null, null);
        arena.append(SemanticEventType.BUFFER_WRITE, 7L, 0L, vertexBytes, 0L, lease, owned);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 7L, 1L, 0L, 0L, null, null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 41L, 1L, 0L, 0L,
                new top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts(0, 0, 1, 1,
                        new long[]{2L}, 0L, new long[]{1L}, 0L, true, true, false), null);
        arena.append(SemanticEventType.VIEWPORT, 0L, 0L, 1L, 1L, null, null);
        SemanticPipelineFacts facts = new SemanticPipelineFacts("stage6", "vertex", "fragment", topology,
                false, "FILL", "NONE", false, 0.0f, 0.0f,
                new SemanticColorTarget[]{new SemanticColorTarget("RGBA8_UNORM", 15, "NONE")});
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, facts, null);
        SemanticShaderInterface shader = position
                ? new SemanticShaderInterface(new String[0], new int[0], new int[0],
                        new int[0], new int[0], new int[0], new int[0],
                        new String[]{"Position"}, new int[]{2}, new int[]{35665}, 17L)
                : new SemanticShaderInterface(new String[0], new int[0], new int[0],
                        new int[0], new int[0], new int[0], new int[0],
                        new String[0], new int[0], new int[0], 17L);
        arena.append(SemanticEventType.SHADER_PREPARE, 0L, 0L, 0L, 0L,
                new SemanticShaderSourceFacts("vertex", "VERTEX", "", "main",
                        "#version 460\nlayout(location=2) in vec3 Position;\nvoid main(){ gl_Position=vec4(Position,1.0); }"), null);
        arena.append(SemanticEventType.SHADER_PREPARE, 0L, 0L, 0L, 0L,
                new SemanticShaderSourceFacts("fragment", "FRAGMENT", "", "main",
                        "#version 460\nlayout(location=0) out vec4 Color;\nvoid main(){ Color=vec4(1.0); }"), null);
        arena.append(SemanticEventType.SHADER_PREPARE, 11L, 0L, 1L, 0L, shader, null);
        SemanticPipelineBindingFacts binding = new SemanticPipelineBindingFacts(facts, shader,
                SemanticStageInterfaceFacts.empty(),
                "#version 460\nlayout(location=2) in vec3 Position;\nvoid main(){ gl_Position=vec4(Position,1.0); }",
                "#version 460\nlayout(location=0) out vec4 Color;\nvoid main(){ Color=vec4(1.0); }");
        arena.append(SemanticEventType.PIPELINE_BIND, 41L, 10L, 11L, 17L,
                Long.valueOf(position ? 1L : 0L), binding);
        SemanticVertexAttribute[] attributes = position
                ? new SemanticVertexAttribute[]{new SemanticVertexAttribute("Position", 0, "RGB32_FLOAT")}
                : new SemanticVertexAttribute[]{new SemanticVertexAttribute("Color", 0, "RGB32_FLOAT")};
        SemanticVertexBinding vertex = new SemanticVertexBinding(new SemanticBufferRange(7L, 0L, vertexBytes, 1L),
                new SemanticOwnershipSnapshot(7L, 1L, new SemanticOwnedRange[]{owned}),
                12, 0, -1, -1, attributes);
        if (position) {
            arena.append(SemanticEventType.VERTEX_BIND, 41L, 0L, 7L, 0L, vertexBytes, 1L, 12L, 0L, vertex);
        }
        for (int draw = 0; draw < drawCount; draw++) {
            arena.append(SemanticEventType.DIRECT_DRAW, 41L, 0L, 0L, elementCount, -1L, 1L, 0L, null, null);
        }
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 2L, 1L, 1L, 41L,
                new SemanticAttachmentFacts(2L, 1L, true, 2L, 41L, 3L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        float[] matrix = new float[16];
        matrix[0] = matrix[5] = matrix[10] = matrix[15] = 1.0f;
        arena.append(SemanticEventType.VIEW_MATRIX, 0L, 0L, 0L, 0L,
                new SemanticViewState(MatrixLayout.COLUMN_MAJOR, matrix, matrix,
                        0.0, 0.0, 0.0, 0.0f, 0.0f, 100.0f), null);
        arena.append(SemanticEventType.ENVIRONMENT, 0L, 0L, 0L, 0L,
                new SemanticEnvironmentState("NONE", 0, 0, 0, 1, 0, 1, 0, 1, 1, 1), null);
        arena.append(SemanticEventType.WORLD_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 2L, 1L, 1L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 9L, 0L, 0L, 0L, null, null);
        return SemanticFramePackage.seal(9L, arena.seal());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
