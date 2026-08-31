package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.rt.renderer.api.BeginRenderPassCommand;
import top.ceroxe.rt.renderer.api.BindBindingSetCommand;
import top.ceroxe.rt.renderer.api.BindGraphicsPipelineCommand;
import top.ceroxe.rt.renderer.api.BindIndexBufferCommand;
import top.ceroxe.rt.renderer.api.BindVertexBufferCommand;
import top.ceroxe.rt.renderer.api.BindingKey;
import top.ceroxe.rt.renderer.api.BindingSet;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.ClearValue;
import top.ceroxe.rt.renderer.api.DrawCommand;
import top.ceroxe.rt.renderer.api.DrawIndexedCommand;
import top.ceroxe.rt.renderer.api.EndRenderPassCommand;
import top.ceroxe.rt.renderer.api.GraphicsPipelineState;
import top.ceroxe.rt.renderer.api.IndexFormat;
import top.ceroxe.rt.renderer.api.LoadOp;
import top.ceroxe.rt.renderer.api.RenderAttachment;
import top.ceroxe.rt.renderer.api.RenderCommand;
import top.ceroxe.rt.renderer.api.RenderPassDescriptor;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.SamplerState;
import top.ceroxe.rt.renderer.api.SetScissorCommand;
import top.ceroxe.rt.renderer.api.SetViewportCommand;
import top.ceroxe.rt.renderer.api.StoreOp;
import top.ceroxe.rt.renderer.api.TextureView;
import top.ceroxe.rt.renderer.api.Viewport;
import top.ceroxe.rt.renderer.api.ScissorRectangle;

/** Builds one exact generic graphics command sequence from an admitted G2 draw. */
final class G3GraphicsCommandBuilder {
    private G3GraphicsCommandBuilder() { }

    static List<RenderCommand> build(G3FullDrawPackageAdmission.Admission admission,
            G3FullDrawPackageAdmission.DrawPlan plan) {
        if (admission == null || !admission.accepted()) throw new IllegalArgumentException("graphics admission is incomplete");
        SemanticWorldFrame.Draw draw = plan.draw();
        GraphicsPipelineState pipeline = G3GraphicsPipelineCompiler.compile(draw.pipeline());
        TextureView output = admission.output();
        RenderPassDescriptor pass = RenderPassDescriptor.color(admission.frame().width(), admission.frame().height(),
                List.of(RenderAttachment.cleared(output, StoreOp.STORE, new ClearValue.Color(0f, 0f, 0f, 1f))));
        ArrayList<RenderCommand> commands = new ArrayList<>();
        commands.add(new BeginRenderPassCommand(pass));
        commands.add(new BindGraphicsPipelineCommand(pipeline));
        commands.add(new SetViewportCommand(new Viewport(0f, 0f, admission.frame().width(), admission.frame().height(), 0f, 1f)));
        commands.add(new SetScissorCommand(new ScissorRectangle(0, 0, admission.frame().width(), admission.frame().height())));
        if (!pipeline.program().bindingLayout().entries().isEmpty()) {
            commands.add(BindBindingSetCommand.fixed(bindings(pipeline, draw, admission)));
        }
        for (SemanticWorldFrame.BufferBinding vertex : draw.vertexBuffers()) {
            var buffer = admission.resources().buffer(vertex.resource());
            commands.add(new BindVertexBufferCommand(vertex.slot(), new ResourceSlice.BufferSlice(buffer,
                    new top.ceroxe.rt.renderer.api.ByteRange(vertex.offset(), vertex.length()))));
        }
        if (draw.indexed()) {
            var index = admission.resources().buffer(draw.indexBuffer());
            IndexFormat format = draw.indexEncoding() == top.ceroxe.mcvulkanrt.semantic.SemanticDrawState.IndexEncoding.UINT16
                    ? IndexFormat.UINT16 : IndexFormat.UINT32;
            commands.add(new BindIndexBufferCommand(new ResourceSlice.BufferSlice(index,
                    new ByteRange(draw.indexOffset(), draw.indexLength())), format));
            commands.add(new DrawIndexedCommand(draw.elementCount(), draw.instanceCount(), draw.firstElement(),
                    draw.baseVertex(), draw.firstInstance()));
        } else {
            commands.add(new DrawCommand(draw.elementCount(), draw.instanceCount(), draw.baseVertex(), draw.firstInstance()));
        }
        commands.add(new EndRenderPassCommand());
        return List.copyOf(commands);
    }

    private static BindingSet bindings(GraphicsPipelineState pipeline, SemanticWorldFrame.Draw draw,
            G3FullDrawPackageAdmission.Admission admission) {
        Map<BindingKey, List<BindingSet.Value>> values = new LinkedHashMap<>();
        List<top.ceroxe.rt.renderer.api.BindingLayoutEntry> entries = pipeline.program().bindingLayout().entries();
        List<top.ceroxe.mcvulkanrt.semantic.PipelineState.InterfaceBinding> facts = draw.pipeline().shaders()
                .interfaceContract().orElseThrow().bindings();
        for (int index = 0; index < entries.size(); index++) {
            var entry = entries.get(index);
            var fact = facts.get(index);
            if (fact.arrayElements() != 1) throw new IllegalArgumentException("graphics binding arrays are not supported yet");
            BindingSet.Value value;
            if (fact.kind() == top.ceroxe.mcvulkanrt.semantic.PipelineState.UniformKind.UNIFORM_BUFFER) {
                var uniform = draw.uniforms().stream().filter(candidate -> candidate.name().equals(fact.name())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("uniform buffer binding is absent: " + fact.name()));
                var buffer = admission.resources().buffer(uniform.resource());
                value = new BindingSet.BufferValue(buffer, new ByteRange(uniform.offset(), uniform.length()), entry.type());
            } else if (fact.kind() == top.ceroxe.mcvulkanrt.semantic.PipelineState.UniformKind.SAMPLER) {
                var texture = draw.textures().stream().filter(candidate -> candidate.name().equals(fact.name())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("sampled texture binding is absent: " + fact.name()));
                value = new BindingSet.CombinedImageSamplerValue(admission.resources().textureView(texture.textureView()),
                        admission.resources().sampler(texture.sampler()));
            } else {
                throw new IllegalArgumentException("texel buffer binding is not supported");
            }
            values.put(entry.key(), List.of(value));
        }
        return new BindingSet(pipeline.program().bindingLayout(), values);
    }
}
