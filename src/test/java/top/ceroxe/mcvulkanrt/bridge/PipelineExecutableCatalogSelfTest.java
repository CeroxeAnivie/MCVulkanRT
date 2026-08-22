package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;

/** Verifies executable lookup follows GL-cache identity, not wrapper identity. */
public final class PipelineExecutableCatalogSelfTest {
    private PipelineExecutableCatalogSelfTest() {
    }

    public static void main(String[] args) {
        verifyEquivalentPipelineUsesUniqueStructuralExecutable();
        verifyAmbiguousStructuralExecutableCannotBeGuessed();
        verifyCacheClearDropsEveryAssociation();
        System.out.println("PIPELINE_EXECUTABLE_CATALOG_OK");
    }

    private static void verifyEquivalentPipelineUsesUniqueStructuralExecutable() {
        PipelineExecutableCatalog catalog = new PipelineExecutableCatalog(4);
        RenderPipeline compiled = pipeline("shader_vertex", "shader_fragment");
        RenderPipeline laterBinding = pipeline("shader_vertex", "shader_fragment");
        PipelineExecutable executable = PipelineExecutable.own("vertex source", "fragment source", 1);
        catalog.recordPipeline(compiled, executable);
        require(catalog.resolve(compiled).equals(executable), "identity executable lookup changed");
        require(catalog.resolve(laterBinding).equals(executable),
                "equal pipeline wrapper did not resolve its unique GL executable");
    }

    private static void verifyAmbiguousStructuralExecutableCannotBeGuessed() {
        PipelineExecutableCatalog catalog = new PipelineExecutableCatalog(4);
        RenderPipeline first = pipeline("shared_vertex", "shared_fragment");
        RenderPipeline second = pipeline("shared_vertex", "shared_fragment");
        RenderPipeline unknown = pipeline("shared_vertex", "shared_fragment");
        PipelineExecutable firstSource = PipelineExecutable.own("vertex source one", "fragment source", 1);
        PipelineExecutable secondSource = PipelineExecutable.own("vertex source two", "fragment source", 2);
        catalog.recordPipeline(first, firstSource);
        catalog.recordPipeline(second, secondSource);
        require(catalog.resolve(first).equals(firstSource) && catalog.resolve(second).equals(secondSource),
                "exact executable association changed after conflict");
        require(catalog.resolve(unknown) == null,
                "ambiguous executable source was guessed for an unrelated equal wrapper");
    }

    private static void verifyCacheClearDropsEveryAssociation() {
        PipelineExecutableCatalog catalog = new PipelineExecutableCatalog(2);
        RenderPipeline source = pipeline("reload_vertex", "reload_fragment");
        catalog.recordPipeline(source, PipelineExecutable.own("vertex source", "fragment source", 1));
        catalog.clear();
        require(catalog.preparedPipelineCount() == 0 && catalog.resolve(source) == null,
                "pipeline-cache clear retained stale executable state");
    }

    private static RenderPipeline pipeline(String vertex, String fragment) {
        return RenderPipeline.builder().withLocation("catalog_oracle")
                .withVertexShader(vertex).withFragmentShader(fragment)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).build();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
