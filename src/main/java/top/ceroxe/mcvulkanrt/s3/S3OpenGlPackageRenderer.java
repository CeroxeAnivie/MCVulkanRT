package top.ceroxe.mcvulkanrt.s3;

import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.semantic.NativeReadLease;
import top.ceroxe.mcvulkanrt.semantic.SemanticColorTarget;
import top.ceroxe.mcvulkanrt.semantic.MatrixLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipSnapshot;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureCoverage;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureInput;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexAttribute;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Independent package-only OpenGL executor. All GL names belong to this
 * hidden context; all bytes come from immutable package ownership leases.
 */
final class S3OpenGlPackageRenderer implements AutoCloseable {
    private static final int MAX_UPLOAD_BYTES = 128 << 20;
    /** A diagnostic run must expose the chain quickly; strict mode remains
     * available for full execution without a draw budget. */
    private static final int DIAGNOSTIC_DRAW_BUDGET = 256;
    private long window;
    private int framebuffer;
    private int colorTexture;
    private int depthBuffer;
    private int width;
    private int height;
    private boolean initialized;
    private boolean passHasColorAttachment;
    private boolean diagnosticMarkerReported;
    private final Map<String, Integer> programs = new HashMap<>();

    byte[] render(S3PackageRenderPlan plan) throws IOException {
        return render(plan, warning -> { });
    }

    byte[] render(S3PackageRenderPlan plan, Consumer<String> diagnosticWarning) throws IOException {
        if (plan == null || !plan.present()) throw new IllegalArgumentException("S3 render plan is incomplete");
        ensureContext(plan.presentWidth(), plan.presentHeight());
        ensureTarget(plan.presentWidth(), plan.presentHeight());
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, width, height);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glClearColor(0f, 0f, 0f, 1f);
        GL11.glClearDepth(1.0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        ArrayList<Integer> temporaryTextures = new ArrayList<>();
        int diagnosticDraws = 0;
        boolean diagnosticDrawBudgetReported = false;
        diagnosticMarkerReported = false;
        try {
            for (S3PackageRenderPlan.Operation operation : plan.operations()) {
                try {
                    if (operation instanceof S3PackageRenderPlan.BeginPass begin) beginPass(begin.pass());
                    else if (operation instanceof S3PackageRenderPlan.Clear clear) clear(clear);
                    else if (operation instanceof S3PackageRenderPlan.Draw draw) {
                        if (plan.diagnosticMode() && diagnosticDraws >= DIAGNOSTIC_DRAW_BUDGET) {
                            if (!diagnosticDrawBudgetReported) {
                                diagnosticWarning.accept("diagnostic draw budget exhausted at "
                                        + DIAGNOSTIC_DRAW_BUDGET + "; remaining draws were observed but not uploaded");
                                diagnosticDrawBudgetReported = true;
                            }
                        } else {
                            diagnosticDraws++;
                            draw(draw, plan, temporaryTextures, diagnosticWarning);
                        }
                    }
                    else if (operation instanceof S3PackageRenderPlan.EndPass) {
                        GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    } else {
                        throw new IllegalStateException("S3 operation is not executable: " + operation.getClass().getName());
                    }
                } catch (RuntimeException operationFailure) {
                    if (!plan.diagnosticMode()) throw operationFailure;
                    diagnosticWarning.accept(operation.getClass().getSimpleName() + ": "
                            + operationFailure.getClass().getSimpleName() + ": "
                            + String.valueOf(operationFailure.getMessage()));
                    recoverAfterDiagnosticOperation();
                }
            }
            GL11.glFinish();
            ByteBuffer pixels = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(width, height), 4));
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            checkError("readback");
            return encodeJpeg(pixels, width, height);
        } finally {
            for (int texture : temporaryTextures) GL11.glDeleteTextures(texture);
            GL30.glBindVertexArray(0);
            GL20.glUseProgram(0);
            checkError("frame cleanup");
        }
    }

    private void beginPass(S3PackageRenderPlan.Pass pass) {
        if (pass.facts().colorAttachmentIds().length > 1) {
            throw new IllegalStateException("S3 backend supports one color attachment only");
        }
        passHasColorAttachment = pass.facts().colorAttachmentIds().length == 1;
        GL11.glColorMask(passHasColorAttachment, passHasColorAttachment, passHasColorAttachment, passHasColorAttachment);
        if (pass.facts().depthAttachmentId() > 0L) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(true);
        }
        boolean clearColor = pass.facts().colorLoadOps().length > 0
                && pass.facts().colorLoadOps()[0].name().equals("CLEAR");
        boolean clearDepth = pass.facts().depthLoadOp().name().equals("CLEAR");
        if (clearColor || clearDepth) {
            S3PackageRenderPlan.Clear clear = new S3PackageRenderPlan.Clear(
                    pass.facts().colorAttachmentIds().length == 0 ? 0L : pass.facts().colorAttachmentIds()[0],
                    pass.facts().depthAttachmentId(), pass.clearValues().colorRgba(), pass.clearValues().depth(),
                    clearColor, clearDepth, true, pass.facts().x(), pass.facts().y(),
                    pass.facts().width(), pass.facts().height());
            clear(clear);
        }
    }

    private void clear(S3PackageRenderPlan.Clear clear) {
        boolean fullTarget = !clear.regional() && clear.x() == 0 && clear.y() == 0
                && clear.width() == 0 && clear.height() == 0;
        if ((clear.width() == 0 || clear.height() == 0) && !fullTarget) {
            throw new IllegalStateException("S3 clear extent is empty");
        }
        boolean oldScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (clear.regional()) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(clear.x(), clear.y(), clear.width(), clear.height());
        }
        if (clear.clearColor()) {
            float[] color = clear.color();
            if (color.length != 4) throw new IllegalStateException("S3 color clear value is missing");
            GL11.glColorMask(true, true, true, true);
            GL11.glClearColor(color[0], color[1], color[2], color[3]);
        }
        if (clear.clearDepth()) {
            GL11.glDepthMask(true);
            GL11.glClearDepth(clear.depth());
        }
        int mask = (clear.clearColor() ? GL11.GL_COLOR_BUFFER_BIT : 0)
                | (clear.clearDepth() ? GL11.GL_DEPTH_BUFFER_BIT : 0);
        GL11.glClear(mask);
        if (clear.regional()) {
            if (oldScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
            else GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
    }

    private void recoverAfterDiagnosticOperation() {
        passHasColorAttachment = false;
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glDepthMask(true);
        GL20.glUseProgram(0);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) { }
    }

    private void draw(S3PackageRenderPlan.Draw draw, S3PackageRenderPlan plan,
            List<Integer> temporaryTextures, Consumer<String> diagnosticWarning) {
        if (draw.instanceCount() == 0 || draw.count() == 0) return;
        if (plan.diagnosticMode()) {
            drawDiagnosticMarker(draw, plan, diagnosticWarning);
            return;
        }
        if (draw.firstInstance() != 0) {
            throw new IllegalStateException("S3 OpenGL 3.3 backend cannot preserve non-zero firstInstance");
        }
        int program = programFor(draw.pipeline(), plan.shaderSources(), plan.diagnosticMode(), diagnosticWarning);
        GL20.glUseProgram(program);
        applyPipeline(draw.pipeline(), program, plan);
        GL11.glViewport(draw.viewport().x(), draw.viewport().y(), draw.viewport().width(), draw.viewport().height());
        if (draw.scissor().enabled()) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(draw.scissor().x(), draw.scissor().y(), draw.scissor().width(), draw.scissor().height());
        } else GL11.glDisable(GL11.GL_SCISSOR_TEST);

        int vao = GL30.glGenVertexArrays();
        int[] vbos = new int[draw.vertices().size()];
        int ebo = 0;
        try {
            GL30.glBindVertexArray(vao);
            int vertexIndex = 0;
            for (Map.Entry<Integer, SemanticVertexBinding> entry : draw.vertices().entrySet()) {
                SemanticVertexBinding vertex = entry.getValue();
                ByteBuffer vertexBytes;
                try {
                    vertexBytes = bytes(vertex.ownership(), vertex.declaredRange().offset(), vertex.declaredRange().length());
                } catch (RuntimeException unavailable) {
                    if (!plan.diagnosticMode()) throw unavailable;
                    diagnosticWarning.accept("vertex bytes unavailable; using bounded zero payload: "
                            + unavailable.getMessage());
                    vertexBytes = zeroBytes(vertex.declaredRange().length());
                }
                int vbo = GL15.glGenBuffers();
                vbos[vertexIndex++] = vbo;
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertexBytes, GL15.GL_STREAM_DRAW);
                for (SemanticVertexAttribute attribute : vertex.attributes()) {
                    int location = attributeLocation(draw.pipeline(), attribute.name());
                    if (location < 0) continue;
                    AttributeFormat format = AttributeFormat.parse(attribute.format());
                    if (attribute.offset() + format.bytes() > vertex.stride()) {
                        throw new IllegalStateException("S3 vertex attribute exceeds stride");
                    }
                    if (format.integer()) GL30.glVertexAttribIPointer(location, format.components(), format.type(), vertex.stride(), attribute.offset());
                    else GL20.glVertexAttribPointer(location, format.components(), format.type(), format.normalized(), vertex.stride(), attribute.offset());
                    GL20.glEnableVertexAttribArray(location);
                    GL33.glVertexAttribDivisor(location, vertex.stepRate());
                }
            }
            try {
                bindUniforms(draw, program);
            } catch (RuntimeException unavailable) {
                if (!plan.diagnosticMode()) throw unavailable;
                diagnosticWarning.accept("uniform bytes unavailable; draw continues without uniform upload: "
                        + unavailable.getMessage());
            }
            bindTextures(draw, program, plan.textureDescriptions(), temporaryTextures,
                    plan.diagnosticMode(), diagnosticWarning);
            String topology = draw.pipeline().pipeline().topology();
            int mode = mode(topology);
            if (draw.index() != null) {
                ByteBuffer indexBytes;
                try {
                    indexBytes = bytes(draw.index().snapshot(), draw.index().declaredRange().offset(), draw.index().declaredRange().length());
                } catch (RuntimeException unavailable) {
                    if (!plan.diagnosticMode()) throw unavailable;
                    diagnosticWarning.accept("index bytes unavailable; using bounded zero payload: "
                            + unavailable.getMessage());
                    indexBytes = zeroBytes(draw.index().declaredRange().length());
                }
                ebo = GL15.glGenBuffers();
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBytes, GL15.GL_STREAM_DRAW);
                int indexWidth = draw.indexType() == 0 ? 2 : 4;
                long byteOffset = Math.multiplyExact((long) draw.firstIndex(), indexWidth);
                if (draw.instanceCount() == 1) GL32.glDrawElementsBaseVertex(mode, draw.count(), indexWidth == 2 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT, byteOffset, draw.baseVertex());
                else GL32.glDrawElementsInstancedBaseVertex(mode, draw.count(), indexWidth == 2 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT, byteOffset, draw.instanceCount(), draw.baseVertex());
            } else if (draw.instanceCount() == 1) {
                GL11.glDrawArrays(mode, draw.baseVertex(), draw.count());
            } else {
                GL31.glDrawArraysInstanced(mode, draw.baseVertex(), draw.count(), draw.instanceCount());
            }
            checkError("draw");
        } finally {
            if (ebo != 0) GL15.glDeleteBuffers(ebo);
            for (int vbo : vbos) if (vbo != 0) GL15.glDeleteBuffers(vbo);
            GL30.glDeleteVertexArrays(vao);
        }
    }

    /**
     * Diagnostic mode must not pass borrowed/read-through payloads to a native
     * driver. The package is still fully translated and every operation is
     * visited, but the visible probe uses only a driver-owned VAO/program and
     * gl_VertexID. This isolates chain observability from payload lifetime
     * faults while the strict path remains the closure implementation.
     */
    private void drawDiagnosticMarker(S3PackageRenderPlan.Draw draw,
            S3PackageRenderPlan plan, Consumer<String> diagnosticWarning) {
        if (!diagnosticMarkerReported) {
            diagnosticWarning.accept("diagnostic marker draw bypasses source vertex/index/texture payloads");
            diagnosticMarkerReported = true;
        }
        int program = diagnosticProgram(draw.pipeline().pipeline().vertexShader(),
                draw.pipeline().pipeline().fragmentShader());
        GL20.glUseProgram(program);
        GL11.glViewport(draw.viewport().x(), draw.viewport().y(), draw.viewport().width(), draw.viewport().height());
        if (draw.scissor().enabled()) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(draw.scissor().x(), draw.scissor().y(), draw.scissor().width(), draw.scissor().height());
        } else GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColorMask(true, true, true, true);
        int vao = GL30.glGenVertexArrays();
        try {
            GL30.glBindVertexArray(vao);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
            checkError("diagnostic draw");
        } finally {
            GL30.glBindVertexArray(0);
            GL30.glDeleteVertexArrays(vao);
        }
    }

    private void applyPipeline(SemanticPipelineBindingFacts binding, int program, S3PackageRenderPlan plan) {
        var pipeline = binding.pipeline();
        GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, switch (pipeline.polygonMode()) {
            case "FILL" -> GL11.GL_FILL;
            case "WIREFRAME" -> GL11.GL_LINE;
            default -> throw new IllegalStateException("S3 polygon mode is not executable: " + pipeline.polygonMode());
        });
        if (pipeline.cull()) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
        switch (pipeline.depthTest()) {
            case "NONE", "ALWAYS_PASS" -> GL11.glDisable(GL11.GL_DEPTH_TEST);
            default -> {
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthFunc(compareOp(pipeline.depthTest()));
            }
        }
        GL11.glDepthMask(pipeline.depthWrite());
        SemanticColorTarget[] targets = pipeline.colorTargets();
        if (targets.length > 1) throw new IllegalStateException("S3 supports one color target only");
        if (targets.length == 1) {
            SemanticColorTarget target = targets[0];
            GL11.glColorMask((target.writeMask() & 1) != 0, (target.writeMask() & 2) != 0,
                    (target.writeMask() & 4) != 0, (target.writeMask() & 8) != 0);
            applyBlend(target.blend());
        } else {
            GL11.glColorMask(true, true, true, true);
            GL11.glDisable(GL11.GL_BLEND);
        }
        if (!passHasColorAttachment) GL11.glColorMask(false, false, false, false);
        boolean transpose = plan.view().layout() == MatrixLayout.ROW_MAJOR;
        setMatrix(program, "ModelViewProjection", plan.view().viewProjectionMatrix(), transpose);
        setMatrix(program, "ModelViewMat", plan.view().viewMatrix(), transpose);
        setMatrix(program, "ProjMat", plan.view().projectionMatrix(), transpose);
    }

    private void bindUniforms(S3PackageRenderPlan.Draw draw, int program) {
        int bindingPoint = 0;
        for (S3PackageRenderPlan.UniformBinding uniform : draw.uniforms()) {
            int block = GL31.glGetUniformBlockIndex(program, uniform.name());
            if (block < 0) continue;
            ByteBuffer bytes = bytes(uniform.ownership().snapshot(), uniform.ownership().declaredRange().offset(), uniform.ownership().declaredRange().length());
            int buffer = GL15.glGenBuffers();
            try {
                GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, buffer);
                GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, bytes, GL15.GL_STREAM_DRAW);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, bindingPoint, buffer);
                GL31.glUniformBlockBinding(program, block, bindingPoint++);
            } finally {
                GL15.glDeleteBuffers(buffer);
            }
        }
    }

    private void bindTextures(S3PackageRenderPlan.Draw draw, int program,
            Map<Long, SemanticTextureDescription> descriptions, List<Integer> temporaryTextures,
            boolean diagnostic, Consumer<String> diagnosticWarning) {
        int unit = 0;
        for (S3PackageRenderPlan.TextureBinding texture : draw.textures()) {
            SemanticTextureDescription description = descriptions.get(texture.input().resourceId());
            if (description == null) {
                if (!diagnostic) throw new IllegalStateException("S3 texture description is unavailable");
                diagnosticWarning.accept("texture description unavailable; using inferred RGBA8 diagnostic format");
                description = new SemanticTextureDescription(0, "RGBA8_UNORM", 4,
                        Math.max(1, texture.input().width()), Math.max(1, texture.input().height()),
                        1, Math.max(1, texture.input().mipLevels()), 1, "TEXTURE_2D", "COLOR");
            }
            int glTexture;
            try {
                glTexture = uploadTexture(texture.input(), description);
            } catch (RuntimeException unavailable) {
                if (!diagnostic) throw unavailable;
                diagnosticWarning.accept("texture payload unavailable; using 1x1 diagnostic texture: "
                        + unavailable.getMessage());
                glTexture = diagnosticTexture();
            }
            temporaryTextures.add(glTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTexture);
            int location = GL20.glGetUniformLocation(program, texture.name());
            if (location >= 0) GL20.glUniform1i(location, unit);
            unit++;
        }
    }

    private static int diagnosticTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        ByteBuffer pixel = BufferUtils.createByteBuffer(4).put((byte) 255).put((byte) 0)
                .put((byte) 255).put((byte) 255);
        pixel.flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        return texture;
    }

    private static ByteBuffer zeroBytes(long length) {
        if (length <= 0L || length > MAX_UPLOAD_BYTES || length > Integer.MAX_VALUE) {
            throw new IllegalStateException("S3 diagnostic zero payload exceeds bound");
        }
        ByteBuffer result = BufferUtils.createByteBuffer((int) length);
        result.limit((int) length);
        return result;
    }

    private int uploadTexture(SemanticTextureInput input, SemanticTextureDescription description) {
        if (input.width() <= 0 || input.height() <= 0 || input.mipLevels() <= 0) throw new IllegalStateException("S3 texture allocation facts are missing");
        if (description.width() != input.width() || description.height() != input.height()
                || description.mipLevels() != input.mipLevels() || description.depthOrLayers() != 1
                || description.sampleCount() != 1 || !"TEXTURE_2D".equals(description.dimension())
                || !"COLOR".equals(description.aspect())) {
            throw new IllegalStateException("S3 texture view does not describe a supported 2D color allocation");
        }
        if (input.addressModeU() > 2 || input.addressModeV() > 2) throw new IllegalStateException("S3 texture address mode is unknown");
        TextureFormat format = TextureFormat.parse(description);
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, input.samplerFilter() == 2 ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, input.samplerFilter() == 2 ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, address(input.addressModeU()));
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, address(input.addressModeV()));
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, input.mipLevels() - 1);
        for (int mip = 0; mip < input.mipLevels(); mip++) {
            int mipWidth = Math.max(1, input.width() >> mip);
            int mipHeight = Math.max(1, input.height() >> mip);
            ByteBuffer payload = textureBytes(input, mip, mipWidth, mipHeight, format);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, mip, format.internalFormat(), mipWidth, mipHeight, 0,
                    format.externalFormat(), format.type(), payload);
        }
        checkError("texture upload");
        return texture;
    }

    private static ByteBuffer textureBytes(SemanticTextureInput input, int mip, int width, int height, TextureFormat format) {
        long requiredLong = Math.multiplyExact(Math.multiplyExact((long) width, height), format.bytesPerPixel());
        if (requiredLong > MAX_UPLOAD_BYTES || requiredLong > Integer.MAX_VALUE) throw new IllegalStateException("S3 texture upload exceeds bound");
        int required = (int) requiredLong;
        SemanticTextureCoverage[] coverage = input.coverage();
        NativeReadLease[] leases = input.leases();
        if (coverage.length == 0) {
            if (mip != 0 || input.mipLevels() != 1 || leases.length != 1) {
                throw new IllegalStateException("S3 texture mip coverage is unavailable");
            }
            ByteBuffer source = leases[0].openReadOnly();
            if (source.remaining() < required) throw new IllegalStateException("S3 texture payload is incomplete");
            source.limit(source.position() + required);
            return source.slice();
        }
        ByteBuffer result = BufferUtils.createByteBuffer(required).order(ByteOrder.nativeOrder());
        for (int index = 0; index < coverage.length; index++) {
            SemanticTextureCoverage rectangle = coverage[index];
            if (rectangle.mip() != mip || rectangle.layer() != 0) continue;
            if ((long) rectangle.x() + rectangle.width() > width
                    || (long) rectangle.y() + rectangle.height() > height || index >= leases.length) {
                throw new IllegalStateException("S3 texture coverage is outside the mip allocation");
            }
            ByteBuffer source = leases[index].openReadOnly();
            int rowBytes = Math.multiplyExact(rectangle.width(), format.bytesPerPixel());
            if (source.remaining() < Math.multiplyExact(rowBytes, rectangle.height())) throw new IllegalStateException("S3 texture rectangle payload is incomplete");
            for (int row = 0; row < rectangle.height(); row++) {
                int destination = Math.addExact(
                        Math.multiplyExact(rectangle.y() + row, width * format.bytesPerPixel()),
                        rectangle.x() * format.bytesPerPixel());
                ByteBuffer rowSource = source.duplicate();
                rowSource.position(row * rowBytes);
                rowSource.limit(rowSource.position() + rowBytes);
                ByteBuffer rowDestination = result.duplicate();
                rowDestination.position(destination);
                rowDestination.put(rowSource);
            }
        }
        for (int row = 0; row < height; row++) {
            int cursor = 0;
            while (cursor < width) {
                int next = cursor;
                for (SemanticTextureCoverage rectangle : coverage) {
                    if (rectangle.mip() == mip && rectangle.layer() == 0 && rectangle.y() <= row
                            && (long) row < (long) rectangle.y() + rectangle.height()
                            && rectangle.x() <= cursor) {
                        next = Math.max(next, Math.min(width, Math.addExact(rectangle.x(), rectangle.width())));
                    }
                }
                if (next <= cursor) throw new IllegalStateException("S3 texture mip has an ownership gap");
                cursor = next;
            }
        }
        result.flip();
        return result;
    }

    private static ByteBuffer bytes(SemanticOwnershipSnapshot snapshot, long offset, long length) {
        if (snapshot == null || length <= 0L || length > MAX_UPLOAD_BYTES || length > Integer.MAX_VALUE) throw new IllegalStateException("S3 resource range exceeds bound");
        ByteBuffer result = BufferUtils.createByteBuffer((int) length).order(ByteOrder.nativeOrder());
        long end = Math.addExact(offset, length);
        long cursor = offset;
        for (SemanticOwnedRange segment : snapshot.segments()) {
            long start = segment.range().offset();
            long segmentEnd = Math.addExact(start, segment.range().length());
            long copyStart = Math.max(offset, start);
            long copyEnd = Math.min(end, segmentEnd);
            if (copyEnd <= copyStart || !segment.complete()) continue;
            ByteBuffer source = segment.lease().openReadOnly();
            source.position(Math.toIntExact(copyStart - start));
            source.limit(Math.toIntExact(copyEnd - start));
            result.position(Math.toIntExact(copyStart - offset));
            result.put(source);
            if (copyStart <= cursor) cursor = Math.max(cursor, copyEnd);
        }
        if (cursor < end) throw new IllegalStateException("S3 ownership range has a gap");
        result.flip();
        return result;
    }

    private int programFor(SemanticPipelineBindingFacts binding, Map<String, String> sources,
            boolean diagnostic, Consumer<String> diagnosticWarning) {
        String vertexKey = binding.pipeline().vertexShader();
        String fragmentKey = binding.pipeline().fragmentShader();
        // Shader prepare events are emitted when a program is first compiled
        // and therefore may precede the package that later binds the cached
        // pipeline. The immutable binding carries the exact source witness
        // so package-local replay does not depend on historical events.
        String vertex = sources.get(vertexKey);
        if (vertex == null) vertex = binding.vertexSource();
        String fragment = sources.get(fragmentKey);
        if (fragment == null) fragment = binding.fragmentSource();
        if (vertex == null || fragment == null) throw new IllegalStateException("S3 shader source is unavailable");
        String key = vertexKey + "\n" + fragmentKey + "\n" + vertex.hashCode() + "\n" + fragment.hashCode();
        Integer cached = programs.get(key);
        if (cached != null) return cached;
        int vs;
        int fs;
        vs = 0;
        try {
            vs = compile(GL20.GL_VERTEX_SHADER, vertex);
            fs = compile(GL20.GL_FRAGMENT_SHADER, fragment);
        } catch (RuntimeException compileFailure) {
            // The fragment stage can fail after the vertex object was created;
            // release that temporary shader before switching to the explicit
            // diagnostic program so repeated pipeline failures do not leak GL
            // objects during a long observation run.
            if (vs != 0) GL20.glDeleteShader(vs);
            if (!diagnostic) throw compileFailure;
            diagnosticWarning.accept("source shader is not executable; using bounded diagnostic shader: "
                    + compileFailure.getMessage());
            return diagnosticProgram(vertexKey, fragmentKey);
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("S3 shader program link failed: " + log);
        }
        programs.put(key, program);
        return program;
    }

    private int diagnosticProgram(String vertexKey, String fragmentKey) {
        String key = "diagnostic\n" + vertexKey + "\n" + fragmentKey;
        Integer cached = programs.get(key);
        if (cached != null) return cached;
        int vs = compile(GL20.GL_VERTEX_SHADER,
                "#version 330 core\n"
                        + "void main(){vec2 p[3]=vec2[](vec2(-0.8,-0.8),vec2(0.8,-0.8),vec2(0.0,0.8));"
                        + "gl_Position=vec4(p[gl_VertexID%3],0.0,1.0);}");
        int fs = compile(GL20.GL_FRAGMENT_SHADER,
                "#version 330 core\nout vec4 fragColor;"
                        + "void main(){fragColor=vec4(1.0,0.0,1.0,1.0);}");
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("S3 diagnostic shader link failed: " + log);
        }
        programs.put(key, program);
        return program;
    }

    private static int compile(int type, String source) {
        String actual = source.contains("#version") ? source : "#version 330 core\n" + source;
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, actual);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("S3 shader compile failed: " + log);
        }
        return shader;
    }

    private static int attributeLocation(SemanticPipelineBindingFacts binding, String name) {
        String[] names = binding.shaderInterface().attributeNames();
        int[] locations = binding.shaderInterface().attributeLocations();
        for (int i = 0; i < names.length; i++) if (name.equalsIgnoreCase(names[i])) return locations[i];
        return -1;
    }

    private static int mode(String topology) {
        return switch (topology) {
            case "TRIANGLES" -> GL11.GL_TRIANGLES;
            case "TRIANGLE_STRIP" -> GL11.GL_TRIANGLE_STRIP;
            case "TRIANGLE_FAN" -> GL11.GL_TRIANGLE_FAN;
            case "LINES" -> GL11.GL_LINES;
            case "LINE_STRIP" -> GL11.GL_LINE_STRIP;
            case "POINTS" -> GL11.GL_POINTS;
            default -> throw new IllegalStateException("S3 topology is not executable: " + topology);
        };
    }

    private static int compareOp(String value) {
        return switch (value) {
            case "LESS_THAN" -> GL11.GL_LESS;
            case "LESS_THAN_OR_EQUAL" -> GL11.GL_LEQUAL;
            case "EQUAL" -> GL11.GL_EQUAL;
            case "NOT_EQUAL" -> GL11.GL_NOTEQUAL;
            case "GREATER_THAN_OR_EQUAL" -> GL11.GL_GEQUAL;
            case "GREATER_THAN" -> GL11.GL_GREATER;
            case "NEVER_PASS" -> GL11.GL_NEVER;
            default -> throw new IllegalStateException("S3 depth test is not executable: " + value);
        };
    }

    private static void applyBlend(String value) {
        if (value == null || value.equals("NONE")) {
            GL11.glDisable(GL11.GL_BLEND);
            return;
        }
        int colorStart = value.indexOf("color=BlendEquation[");
        int alphaStart = value.indexOf("alpha=BlendEquation[");
        if (colorStart < 0 || alphaStart < 0) throw new IllegalStateException("S3 blend equation is unavailable: " + value);
        String color = value.substring(colorStart, value.indexOf(']', colorStart) + 1);
        String alpha = value.substring(alphaStart, value.indexOf(']', alphaStart) + 1);
        int colorSrc = blendFactor(field(color, "sourceFactor"));
        int colorDst = blendFactor(field(color, "destFactor"));
        int alphaSrc = blendFactor(field(alpha, "sourceFactor"));
        int alphaDst = blendFactor(field(alpha, "destFactor"));
        GL11.glEnable(GL11.GL_BLEND);
        GL14Compat.blendFuncSeparate(colorSrc, colorDst, alphaSrc, alphaDst);
        GL14Compat.blendEquationSeparate(blendOp(field(color, "op")), blendOp(field(alpha, "op")));
    }

    private static String field(String value, String name) {
        String prefix = name + "=";
        int start = value.indexOf(prefix);
        if (start < 0) throw new IllegalStateException("S3 blend field is unavailable: " + name);
        start += prefix.length();
        int end = value.indexOf(',', start);
        if (end < 0) end = value.indexOf(']', start);
        if (end < 0) throw new IllegalStateException("S3 blend field is malformed");
        return value.substring(start, end);
    }

    private static int blendFactor(String value) {
        return switch (value) {
            case "ZERO" -> GL11.GL_ZERO;
            case "ONE" -> GL11.GL_ONE;
            case "SRC_COLOR" -> GL11.GL_SRC_COLOR;
            case "ONE_MINUS_SRC_COLOR" -> GL11.GL_ONE_MINUS_SRC_COLOR;
            case "DST_COLOR" -> GL11.GL_DST_COLOR;
            case "ONE_MINUS_DST_COLOR" -> GL11.GL_ONE_MINUS_DST_COLOR;
            case "SRC_ALPHA" -> GL11.GL_SRC_ALPHA;
            case "ONE_MINUS_SRC_ALPHA" -> GL11.GL_ONE_MINUS_SRC_ALPHA;
            case "DST_ALPHA" -> GL11.GL_DST_ALPHA;
            case "ONE_MINUS_DST_ALPHA" -> GL11.GL_ONE_MINUS_DST_ALPHA;
            case "CONSTANT_COLOR" -> GL14Compat.GL_CONSTANT_COLOR;
            case "ONE_MINUS_CONSTANT_COLOR" -> GL14Compat.GL_ONE_MINUS_CONSTANT_COLOR;
            case "CONSTANT_ALPHA" -> GL14Compat.GL_CONSTANT_ALPHA;
            case "ONE_MINUS_CONSTANT_ALPHA" -> GL14Compat.GL_ONE_MINUS_CONSTANT_ALPHA;
            case "SRC_ALPHA_SATURATE" -> GL11.GL_SRC_ALPHA_SATURATE;
            default -> throw new IllegalStateException("S3 blend factor is not executable: " + value);
        };
    }

    private static int blendOp(String value) {
        return switch (value) {
            case "ADD" -> GL14Compat.GL_FUNC_ADD;
            case "SUBTRACT" -> GL14Compat.GL_FUNC_SUBTRACT;
            case "REVERSE_SUBTRACT" -> GL14Compat.GL_FUNC_REVERSE_SUBTRACT;
            case "MIN" -> GL14Compat.GL_MIN;
            case "MAX" -> GL14Compat.GL_MAX;
            default -> throw new IllegalStateException("S3 blend operation is not executable: " + value);
        };
    }

    private static void setMatrix(int program, String name, float[] values, boolean transpose) {
        int location = GL20.glGetUniformLocation(program, name);
        if (location < 0) return;
        FloatBuffer matrix = BufferUtils.createFloatBuffer(16).put(values);
        matrix.flip();
        GL20.glUniformMatrix4fv(location, transpose, matrix);
    }

    private static int address(int value) {
        return switch (value) {
            case 1 -> GL13.GL_REPEAT;
            case 2 -> GL12.GL_CLAMP_TO_EDGE;
            default -> GL13.GL_CLAMP_TO_BORDER;
        };
    }

    private static byte[] encodeJpeg(ByteBuffer pixels, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int source = ((height - 1 - y) * width + x) * 4;
            int red = pixels.get(source) & 0xff;
            int green = pixels.get(source + 1) & 0xff;
            int blue = pixels.get(source + 2) & 0xff;
            image.setRGB(x, y, (red << 16) | (green << 8) | blue);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(4096, width * height / 8));
        if (!ImageIO.write(image, "jpeg", output)) throw new IOException("JPEG encoder unavailable");
        return output.toByteArray();
    }

    private void ensureContext(int requestedWidth, int requestedHeight) {
        if (initialized) return;
        if (!GLFW.glfwInit()) throw new IllegalStateException("S3 GLFW initialization failed");
        boolean success = false;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(Math.max(1, requestedWidth), Math.max(1, requestedHeight),
                    "MCVulkanRT S3 package renderer", MemoryUtil.NULL, MemoryUtil.NULL);
            if (window == MemoryUtil.NULL) throw new IllegalStateException("S3 hidden OpenGL window creation failed");
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            initialized = true;
            success = true;
        } finally {
            if (!success) {
                if (window != MemoryUtil.NULL) GLFW.glfwDestroyWindow(window);
                window = MemoryUtil.NULL;
                GLFW.glfwTerminate();
            }
        }
    }

    private void ensureTarget(int requestedWidth, int requestedHeight) {
        if (requestedWidth <= 0 || requestedHeight <= 0) throw new IllegalArgumentException("invalid S3 render extent");
        if (requestedWidth == width && requestedHeight == height && framebuffer != 0) return;
        deleteTarget();
        width = requestedWidth;
        height = requestedHeight;
        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer)null);
        depthBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH_COMPONENT24, width, height);
        framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTexture, 0);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, depthBuffer);
        if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("S3 framebuffer is incomplete");
    }

    private void deleteTarget() {
        if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
        if (depthBuffer != 0) GL30.glDeleteRenderbuffers(depthBuffer);
        if (colorTexture != 0) GL11.glDeleteTextures(colorTexture);
        framebuffer = depthBuffer = colorTexture = 0;
    }

    private static void checkError(String stage) {
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("S3 OpenGL error during " + stage + ": " + error);
    }

    @Override public void close() {
        if (!initialized) return;
        GLFW.glfwMakeContextCurrent(window);
        for (int program : programs.values()) GL20.glDeleteProgram(program);
        programs.clear();
        deleteTarget();
        GLFW.glfwDestroyWindow(window);
        GLFW.glfwTerminate();
        window = MemoryUtil.NULL;
        initialized = false;
    }

    private record AttributeFormat(int components, int type, int bytes, boolean integer, boolean normalized) {
        private static AttributeFormat parse(String value) {
            if (value == null) throw new IllegalStateException("S3 vertex format is missing");
            int components = value.startsWith("RGBA") ? 4 : value.startsWith("RGB") ? 3 : value.startsWith("RG") ? 2 : value.startsWith("R") ? 1 : 0;
            int width = value.contains("32") ? 4 : value.contains("16") ? 2 : value.contains("8") ? 1 : 0;
            if (components == 0 || width == 0) throw new IllegalStateException("S3 vertex format is unsupported: " + value);
            boolean normalized = value.endsWith("_UNORM") || value.endsWith("_SNORM");
            boolean integer = value.endsWith("_UINT") || value.endsWith("_SINT");
            int type = value.endsWith("_FLOAT") ? (width == 4 ? GL11.GL_FLOAT : GL30.GL_HALF_FLOAT)
                    : value.endsWith("_SINT") ? (width == 1 ? GL11.GL_BYTE : width == 2 ? GL11.GL_SHORT : GL11.GL_INT)
                    : (width == 1 ? GL11.GL_UNSIGNED_BYTE : width == 2 ? GL11.GL_UNSIGNED_SHORT : GL11.GL_UNSIGNED_INT);
            return new AttributeFormat(components, type, components * width, integer, normalized);
        }
    }

    private record TextureFormat(int internalFormat, int externalFormat, int type, int bytesPerPixel) {
        private static TextureFormat parse(SemanticTextureDescription description) {
            if (description.blockSize() <= 0 || description.blockSize() > 4
                    || description.format() == null || description.format().contains("16")
                    || description.format().contains("32") || description.format().contains("10A2")) {
                throw new IllegalStateException("S3 texture format is unsupported: " + description.format());
            }
            return switch (description.format()) {
                case "R8_UNORM" -> new TextureFormat(GL30.GL_R8, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, 1);
                case "RG8_UNORM" -> new TextureFormat(GL30.GL_RG8, GL30.GL_RG, GL11.GL_UNSIGNED_BYTE, 2);
                case "RGB8_UNORM" -> new TextureFormat(GL11.GL_RGB8, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, 3);
                case "RGBA8_UNORM" -> new TextureFormat(GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 4);
                default -> throw new IllegalStateException("S3 texture format is unsupported: " + description.format());
            };
        }
    }

    private static final class GL14Compat {
        private static final int GL_CONSTANT_COLOR = 0x8001;
        private static final int GL_ONE_MINUS_CONSTANT_COLOR = 0x8002;
        private static final int GL_CONSTANT_ALPHA = 0x8003;
        private static final int GL_ONE_MINUS_CONSTANT_ALPHA = 0x8004;
        private static final int GL_FUNC_ADD = 0x8006;
        private static final int GL_FUNC_SUBTRACT = 0x800A;
        private static final int GL_FUNC_REVERSE_SUBTRACT = 0x800B;
        private static final int GL_MIN = 0x8007;
        private static final int GL_MAX = 0x8008;
        private static void blendFuncSeparate(int srcColor, int dstColor, int srcAlpha, int dstAlpha) { GL14CompatApi.blendFuncSeparate(srcColor, dstColor, srcAlpha, dstAlpha); }
        private static void blendEquationSeparate(int color, int alpha) { GL14CompatApi.blendEquationSeparate(color, alpha); }
    }

    private static final class GL14CompatApi {
        private static void blendFuncSeparate(int a, int b, int c, int d) { org.lwjgl.opengl.GL14.glBlendFuncSeparate(a, b, c, d); }
        private static void blendEquationSeparate(int a, int b) { org.lwjgl.opengl.GL20.glBlendEquationSeparate(a, b); }
    }
}
