package top.ceroxe.mcvulkanrt.s3;

import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventType;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticMultiDrawPayload;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassClearValues;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticLoadOp;
import top.ceroxe.mcvulkanrt.semantic.SemanticScissorFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureInput;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.MatrixLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable package-only command plan. Translation is deliberately strict:
 * every physical draw is expanded into an executable draw and every state
 * fact that can affect the result is snapshotted at that draw.
 */
public final class S3PackageRenderPlan {
    private static final int MAX_DRAWS = 1_000_000;

    private final SemanticFramePackage source;
    private final List<Pass> passes;
    private final List<Operation> operations;
    private final SemanticViewState view;
    private final Map<String, String> shaderSources;
    private final Map<Long, SemanticTextureDescription> textureDescriptions;
    private final SemanticEnvironmentState environment;
    private final boolean diagnosticMode;
    private final List<String> diagnosticWarnings;
    private final boolean present;
    private final long presentNanos;
    private final int presentWidth;
    private final int presentHeight;
    private final int drawCount;

    private S3PackageRenderPlan(SemanticFramePackage source, List<Pass> passes,
            List<Operation> operations, SemanticViewState view, Map<String, String> shaderSources,
            Map<Long, SemanticTextureDescription> textureDescriptions,
            SemanticEnvironmentState environment, boolean present, long presentNanos,
            int presentWidth, int presentHeight, int drawCount, boolean diagnosticMode,
            List<String> diagnosticWarnings) {
        this.source = source;
        this.passes = List.copyOf(passes);
        this.operations = List.copyOf(operations);
        this.view = view;
        this.shaderSources = Map.copyOf(shaderSources);
        this.textureDescriptions = Map.copyOf(textureDescriptions);
        this.environment = environment;
        this.diagnosticMode = diagnosticMode;
        this.diagnosticWarnings = List.copyOf(diagnosticWarnings);
        this.present = present;
        this.presentNanos = presentNanos;
        this.presentWidth = presentWidth;
        this.presentHeight = presentHeight;
        this.drawCount = drawCount;
    }

    public static S3PackageRenderPlan translate(SemanticFramePackage packageValue) {
        Objects.requireNonNull(packageValue, "packageValue");
        if (!packageValue.complete()) throw fail("G2 package is incomplete: " + packageValue.firstRejectionReason());
        return translateInternal(packageValue, false, Map.of());
    }

    /**
     * Diagnostic-only translation. An unexecutable event is recorded and
     * omitted so later events can still be observed in the same run. A plan
     * produced here is never a closure proof.
     */
    static S3PackageRenderPlan translateDiagnostic(SemanticFramePackage packageValue) {
        Objects.requireNonNull(packageValue, "packageValue");
        return translateInternal(packageValue, true, Map.of());
    }

    static S3PackageRenderPlan translateDiagnostic(SemanticFramePackage packageValue,
            Map<Long, SemanticTextureDescription> inheritedTextureDescriptions) {
        Objects.requireNonNull(packageValue, "packageValue");
        return translateInternal(packageValue, true, inheritedTextureDescriptions);
    }

    private static S3PackageRenderPlan translateInternal(SemanticFramePackage packageValue, boolean diagnostic,
            Map<Long, SemanticTextureDescription> inheritedTextureDescriptions) {
        Translator translator = new Translator(packageValue, diagnostic, inheritedTextureDescriptions);
        packageValue.replay(translator::accept);
        return translator.finish();
    }

    public SemanticFramePackage source() { return source; }
    /** First pass retained as a compatibility extent accessor. */
    public SemanticRenderPassFacts pass() { return passes.get(0).facts(); }
    public List<Pass> passes() { return passes; }
    public List<Operation> operations() { return operations; }
    public SemanticViewState view() { return view; }
    public Map<String, String> shaderSources() { return shaderSources; }
    public Map<Long, SemanticTextureDescription> textureDescriptions() { return textureDescriptions; }
    public SemanticEnvironmentState environment() { return environment; }
    public boolean diagnosticMode() { return diagnosticMode; }
    public List<String> diagnosticWarnings() { return diagnosticWarnings; }
    public boolean diagnosticIncomplete() { return !diagnosticWarnings.isEmpty() || !source.complete(); }
    public boolean present() { return present; }
    public long presentNanos() { return presentNanos; }
    public int presentWidth() { return presentWidth; }
    public int presentHeight() { return presentHeight; }
    public int drawCount() { return drawCount; }

    public interface Operation { }
    public record BeginPass(Pass pass) implements Operation { }
    public record EndPass(long passId) implements Operation { }

    public record Clear(long colorTargetId, long depthTargetId, float[] color, double depth,
            boolean clearColor, boolean clearDepth, boolean regional, int x, int y, int width, int height)
            implements Operation {
        public Clear {
            color = color == null ? new float[0] : color.clone();
            if (color.length != 0 && color.length != 4 || !Double.isFinite(depth)
                    || x < 0 || y < 0 || width < 0 || height < 0 || !clearColor && !clearDepth) {
                throw new IllegalArgumentException("invalid S3 clear operation");
            }
        }
        @Override public float[] color() { return color.clone(); }
    }

    public record Viewport(int x, int y, int width, int height) {
        public Viewport {
            if (x < 0 || y < 0 || width <= 0 || height <= 0) throw new IllegalArgumentException("invalid S3 viewport");
        }
    }

    public record Scissor(boolean enabled, int x, int y, int width, int height) {
        public Scissor {
            if (x < 0 || y < 0 || width < 0 || height < 0) throw new IllegalArgumentException("invalid S3 scissor");
        }
    }

    public record Draw(long passId, SemanticPipelineBindingFacts pipeline,
            Map<Integer, SemanticVertexBinding> vertices, SemanticOwnershipBinding index,
            int indexType, int baseVertex, int firstIndex, int count, int instanceCount, int firstInstance,
            List<TextureBinding> textures, List<UniformBinding> uniforms, Viewport viewport, Scissor scissor)
            implements Operation {
        public Draw {
            if (passId <= 0L || pipeline == null || !pipeline.complete() || vertices == null
                    || indexType < -1 || indexType > 1 || firstIndex < 0 || count < 0
                    || instanceCount < 0 || firstInstance < 0 || viewport == null || scissor == null) {
                throw new IllegalArgumentException("invalid S3 draw");
            }
            vertices = Map.copyOf(vertices);
            textures = textures == null ? List.of() : List.copyOf(textures);
            uniforms = uniforms == null ? List.of() : List.copyOf(uniforms);
        }
    }

    public record Pass(long id, SemanticRenderPassFacts facts, SemanticRenderPassClearValues clearValues) {
        public Pass {
            if (id <= 0L || facts == null || !facts.complete() || facts.x() < 0 || facts.y() < 0
                    || clearValues == null
                    || !clearValues.complete(facts.colorAttachmentIds().length, facts.depthAttachmentId() > 0L)
                    || facts.depthLoadOp() == SemanticLoadOp.CLEAR
                    && !clearValues.depthPresent()) {
                throw new IllegalArgumentException("invalid S3 pass");
            }
        }
    }

    public record TextureBinding(String name, SemanticTextureInput input) {
        public TextureBinding {
            if (name == null || name.isBlank() || input == null || !input.complete()) {
                throw new IllegalArgumentException("invalid S3 texture binding");
            }
        }
    }

    public record UniformBinding(String name, SemanticOwnershipBinding ownership) {
        public UniformBinding {
            if (name == null || name.isBlank() || ownership == null || !ownership.complete()) {
                throw new IllegalArgumentException("invalid S3 uniform binding");
            }
        }
    }

    private static final class PassState {
        private final Pass pass;
        private SemanticPipelineBindingFacts pipeline;
        private final Map<Integer, SemanticVertexBinding> vertices = new HashMap<>();
        private SemanticOwnershipBinding index;
        private int indexType = -1;
        private final Map<String, TextureBinding> textures = new HashMap<>();
        private final Map<String, UniformBinding> uniforms = new HashMap<>();
        private Viewport viewport;
        private Scissor scissor = new Scissor(false, 0, 0, 0, 0);

        private PassState(Pass pass) {
            this.pass = pass;
            viewport = new Viewport(pass.facts().x(), pass.facts().y(), pass.facts().width(), pass.facts().height());
        }
    }

    private static final class Translator {
        private final SemanticFramePackage source;
        private final boolean diagnostic;
        private final Map<Long, PassState> states = new HashMap<>();
        private final Map<Long, Long> viewToTexture = new HashMap<>();
        private final Map<String, String> shaderSources = new HashMap<>();
        private final Map<Long, SemanticTextureDescription> textureDescriptions = new HashMap<>();
        private final ArrayList<Pass> passes = new ArrayList<>();
        private final ArrayList<Operation> operations = new ArrayList<>();
        private SemanticViewState view;
        private SemanticEnvironmentState environment;
        private PassState active;
        private boolean present;
        private long presentNanos;
        private int presentWidth;
        private int presentHeight;
        private int drawCount;
        private final ArrayList<String> diagnosticWarnings = new ArrayList<>();

        private Translator(SemanticFramePackage source, boolean diagnostic,
                Map<Long, SemanticTextureDescription> inheritedTextureDescriptions) {
            this.source = source;
            this.diagnostic = diagnostic;
            if (inheritedTextureDescriptions != null) {
                textureDescriptions.putAll(inheritedTextureDescriptions);
            }
            if (diagnostic && !source.complete()) {
                warn(null, "package is incomplete: " + source.firstRejectionReason());
            }
        }

        private void accept(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1) {
            try {
                acceptStrict(type, a, b, c, d, e, f, g, ref0, ref1);
            } catch (RuntimeException failure) {
                if (!diagnostic) throw failure;
                warn(type, failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage()));
            }
        }

        private void acceptStrict(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1) {
            switch (type) {
                case RENDER_PASS_BEGIN -> beginPass(a, ref0, ref1);
                case RENDER_PASS_END -> endPass();
                case SHADER_PREPARE -> shaderPrepare(ref0);
                case TEXTURE_CREATE -> textureCreate(a, ref0);
                case TEXTURE_VIEW_CREATE -> textureViewCreate(a, b, ref0);
                case PIPELINE_BIND -> bindPipeline(a, ref1);
                case VERTEX_BIND -> bindVertex(a, b, c, ref0, ref1);
                case INDEX_BIND -> bindIndex(a, b, c, ref0);
                case TEXTURE_BIND -> bindTexture(a, ref0, ref1, b, c);
                case UNIFORM_BIND -> bindUniform(a, ref0, ref1);
                case DYNAMIC_UNIFORM -> bindDynamicUniform(a, ref0, ref1);
                case VIEWPORT -> setViewport(a, b, c, d);
                case SCISSOR -> setScissor(a, b, c, d, e, f, ref0);
                case CLEAR_COLOR -> clearColor(a, ref0);
                case CLEAR_DEPTH -> clearDepth(a, b);
                case CLEAR_COLOR_DEPTH -> clearColorDepth(a, b, c, d, ref0);
                case DIRECT_DRAW -> directDraw(a, b, c, d, e, f, g);
                case MULTI_DRAW -> multiDraw(a, b, c, ref0);
                case INDIRECT_DRAW -> indirectDraw(a, b, c, d, e, ref0);
                case VIEW_MATRIX -> {
                    if (ref0 instanceof SemanticViewState state && state.complete()) view = state;
                }
                case ENVIRONMENT -> {
                    if (ref0 instanceof SemanticEnvironmentState state && state.complete()) environment = state;
                }
                case PRESENT -> {
                    present = true;
                    presentNanos = e;
                    presentWidth = positiveInt(b, "present width");
                    presentHeight = positiveInt(c, "present height");
                }
                default -> { }
            }
        }

        private void beginPass(long id, Object factsObject, Object clearsObject) {
            if (active != null || !(factsObject instanceof SemanticRenderPassFacts facts)
                    || !(clearsObject instanceof SemanticRenderPassClearValues clears)) {
                throw fail("render pass begin is incomplete or nested");
            }
            Pass pass = new Pass(id, facts, clears);
            active = new PassState(pass);
            states.put(id, active);
            passes.add(pass);
            operations.add(new BeginPass(pass));
        }

        private void endPass() {
            if (active == null) throw fail("render pass end has no active pass");
            operations.add(new EndPass(active.pass.id()));
            active = null;
        }

        private void shaderPrepare(Object value) {
            if (!(value instanceof String source)) return;
            int first = source.indexOf('\n');
            int second = first < 0 ? -1 : source.indexOf('\n', first + 1);
            if (first <= 0 || second <= first) return;
            String shader = source.substring(0, first);
            String code = source.substring(second + 1);
            if (!shader.isBlank() && !code.isBlank()) shaderSources.put(shader, code);
        }

        private void textureCreate(long id, Object value) {
            if (value instanceof SemanticTextureDescription description && description.complete()) {
                textureDescriptions.put(id, description);
            }
        }

        private void textureViewCreate(long viewId, long textureId, Object value) {
            viewToTexture.put(viewId, textureId);
            textureCreate(viewId, value);
            if (value instanceof SemanticTextureDescription description && description.complete()) {
                textureDescriptions.put(textureId, description);
            }
        }

        private void bindPipeline(long passId, Object value) {
            PassState state = state(passId);
            if (!(value instanceof SemanticPipelineBindingFacts binding) || !binding.complete()) {
                throw fail("pipeline ABI is unavailable for pass " + passId);
            }
            state.pipeline = binding;
        }

        private void bindVertex(long passId, long slot, long bufferId, Object ref0, Object ref1) {
            PassState state = state(passId);
            if (slot < 0 || slot >= Long.SIZE) throw fail("vertex slot is out of bounds");
            if (bufferId == 0L && ref0 == null && ref1 == null) {
                state.vertices.remove((int)slot);
                return;
            }
            Object value = ref1 instanceof SemanticVertexBinding ? ref1 : ref0;
            if (!(value instanceof SemanticVertexBinding binding) || !binding.complete()) {
                throw fail("vertex binding is unreadable for pass " + passId + " slot " + slot);
            }
            state.vertices.put((int)slot, binding);
        }

        private void bindIndex(long passId, long bufferId, long indexType, Object value) {
            PassState state = state(passId);
            if (bufferId == 0L) {
                state.index = null;
                state.indexType = -1;
                return;
            }
            if (indexType < 0L || indexType > 1L || !(value instanceof SemanticOwnershipBinding binding)
                    || !binding.complete()) throw fail("index binding is unreadable for pass " + passId);
            state.index = binding;
            state.indexType = (int)indexType;
        }

        private void bindTexture(long passId, Object nameValue, Object inputValue, long textureId, long samplerId) {
            PassState state = state(passId);
            if (!(nameValue instanceof String name) || name.isBlank()) throw fail("texture binding name is missing");
            if (textureId == 0L && samplerId == 0L && inputValue == null) {
                state.textures.remove(name);
                return;
            }
            if (!(inputValue instanceof SemanticTextureInput input) || !input.complete()
                    || input.resourceId() != textureId || samplerId <= 0L) {
                throw fail("texture binding is unreadable for pass " + passId + " name " + name);
            }
            state.textures.put(name, new TextureBinding(name, input));
        }

        private void bindUniform(long passId, Object nameValue, Object value) {
            PassState state = state(passId);
            if (!(nameValue instanceof String name) || name.isBlank()) throw fail("uniform binding name is missing");
            if (value == null) {
                state.uniforms.remove(name);
                return;
            }
            if (!(value instanceof SemanticOwnershipBinding binding) || !binding.complete()) {
                throw fail("uniform binding is not owned for pass " + passId + " name " + name);
            }
            state.uniforms.put(name, new UniformBinding(name, binding));
        }

        private void bindDynamicUniform(long passId, Object nameValue, Object value) {
            if (!"NO_OP_UNIFORM".equals(value)) bindUniform(passId, nameValue, value);
        }

        private void setViewport(long x, long y, long width, long height) {
            if (active == null) throw fail("viewport is outside a render pass");
            active.viewport = new Viewport(nonNegativeInt(x, "viewport x"), nonNegativeInt(y, "viewport y"),
                    positiveInt(width, "viewport width"), positiveInt(height, "viewport height"));
        }

        private void setScissor(long passId, long enabled, long x, long y, long width, long height, Object value) {
            PassState state = state(passId);
            if (!(value instanceof SemanticScissorFacts facts) || !facts.complete()
                    || facts.enabled() != (enabled != 0L) || facts.x() != x || facts.y() != y
                    || facts.width() != width || facts.height() != height) throw fail("scissor facts are incomplete");
            state.scissor = new Scissor(facts.enabled(), facts.x(), facts.y(), facts.width(), facts.height());
        }

        private void clearColor(long target, Object value) {
            if (!(value instanceof String encoded)) throw fail("color clear is incomplete");
            float[] color = parseColor(encoded);
            if (active == null) {
                requireStandaloneTarget(target, true);
                operations.add(new Clear(target, 0L, color, 1.0, true, false, false, 0, 0, 0, 0));
                return;
            }
            int width = active.pass.facts().width();
            int height = active.pass.facts().height();
            requireColorTarget(active.pass.facts(), target);
            operations.add(new Clear(target, 0L, color, 1.0, true, false, false, 0, 0, width, height));
        }

        private void clearDepth(long target, long depthBits) {
            double depth = Double.longBitsToDouble(depthBits);
            if (!Double.isFinite(depth) || depth < 0.0 || depth > 1.0) throw fail("depth clear is invalid");
            if (active == null) {
                requireStandaloneTarget(target, false);
                operations.add(new Clear(0L, target, new float[0], depth, false, true, false, 0, 0, 0, 0));
                return;
            }
            int width = active.pass.facts().width();
            int height = active.pass.facts().height();
            requireDepthTarget(active.pass.facts(), target);
            operations.add(new Clear(0L, target, new float[0], depth, false, true, false, 0, 0, width, height));
        }

        private void clearColorDepth(long colorTarget, long depthTarget, long depthBits, long regional, Object value) {
            if (!(value instanceof String encoded)) throw fail("color/depth clear is incomplete");
            int separator = encoded.indexOf(";region=");
            if (separator < 0) throw fail("color/depth clear region is missing");
            float[] color = parseColor(encoded.substring(0, separator));
            int[] region = parseRegion(encoded.substring(separator + 8));
            double depth = Double.longBitsToDouble(depthBits);
            if (!Double.isFinite(depth) || depth < 0.0 || depth > 1.0) throw fail("depth clear is invalid");
            boolean isRegional = regional != 0L;
            if (isRegional) {
                requireColorTarget(active == null ? null : active.pass.facts(), colorTarget);
                requireDepthTarget(active == null ? null : active.pass.facts(), depthTarget);
            } else if (active == null) {
                SemanticTextureDescription colorDescription = requireStandaloneTarget(colorTarget, true);
                SemanticTextureDescription depthDescription = requireStandaloneTarget(depthTarget, false);
                if (colorDescription.width() != depthDescription.width()
                        || colorDescription.height() != depthDescription.height()) {
                    throw fail("full color/depth clear target extents differ");
                }
                operations.add(new Clear(colorTarget, depthTarget, color, depth, true, true, false,
                        0, 0, 0, 0));
                return;
            } else {
                requireColorTarget(active.pass.facts(), colorTarget);
                requireDepthTarget(active.pass.facts(), depthTarget);
            }
            if (!isRegional) {
                region = new int[]{0, 0, active.pass.facts().width(), active.pass.facts().height()};
            }
            if (active == null || region[0] > active.pass.facts().width() - region[2]
                    || region[1] > active.pass.facts().height() - region[3]) {
                throw fail("color/depth clear region is outside the active pass");
            }
            operations.add(new Clear(colorTarget, depthTarget, color, depth, true, true, isRegional,
                    region[0], region[1], region[2], region[3]));
        }

        private void directDraw(long passId, long baseVertex, long firstIndex, long count,
                long indexType, long instanceCount, long firstInstance) {
            addDraw(state(passId), baseVertex, firstIndex, count, indexType, instanceCount, firstInstance);
        }

        private void multiDraw(long passId, long drawCountValue, long indexType, Object payloadValue) {
            PassState state = state(passId);
            int drawCount = nonNegativeInt(drawCountValue, "multi-draw count");
            if (drawCount > MAX_DRAWS || !(payloadValue instanceof SemanticMultiDrawPayload payload)) {
                throw fail("multi-draw children are unavailable");
            }
            long[] first = payload.firstIndexOffsets();
            int[] counts = payload.counts();
            int[] vertices = payload.vertexOffsets();
            boolean indexed = indexType >= 0L;
            if (indexType < -1L || indexType > 1L || counts.length != drawCount || vertices.length != drawCount
                    || indexed && (first.length != drawCount || state.index == null)
                    || !indexed && first.length != 0) throw fail("multi-draw child descriptors are incomplete");
            for (int index = 0; index < drawCount; index++) {
                addDraw(state, vertices[index], indexed ? first[index] : 0L, counts[index], indexType, 1L, 0L);
            }
        }

        private void indirectDraw(long passId, long commandBuffer, long offset, long drawCountValue,
                long indexType, Object decodedValue) {
            PassState state = state(passId);
            int drawCount = nonNegativeInt(drawCountValue, "indirect draw count");
            if (commandBuffer <= 0L || offset < 0L || drawCount > MAX_DRAWS || indexType < -1L || indexType > 1L
                    || !(decodedValue instanceof long[] decoded)) throw fail("indirect draw bytes are unavailable");
            boolean indexed = indexType >= 0L;
            int stride = indexed ? 5 : 4;
            if (decoded.length != Math.multiplyExact(drawCount, stride) || indexed && state.index == null) {
                throw fail("indirect draw child descriptors are incomplete");
            }
            for (int index = 0; index < drawCount; index++) {
                int base = index * stride;
                long count = decoded[base];
                long instances = decoded[base + 1];
                long first = decoded[base + 2];
                long vertex = indexed ? decoded[base + 3] : first;
                long firstInstance = indexed ? decoded[base + 4] : decoded[base + 3];
                addDraw(state, vertex, indexed ? first : 0L, count, indexType, instances, firstInstance);
            }
        }

        private void addDraw(PassState state, long baseVertex, long firstIndex, long count,
                long indexType, long instanceCount, long firstInstance) {
            if (count == 0L) return;
            if (drawCount >= MAX_DRAWS || firstIndex < 0L || count < 0L
                    || instanceCount < 0L || firstInstance < 0L || indexType < -1L || indexType > 1L
                    || indexType >= 0L && state.index == null) {
                throw fail("draw parameters are not executable");
            }
            if (state.pipeline == null || !state.pipeline.complete()) throw fail("draw pipeline ABI is unavailable");
            for (SemanticVertexBinding binding : state.vertices.values()) {
                if (!binding.complete()) throw fail("draw vertex ownership is unreadable");
            }
            operations.add(new Draw(state.pass.id(), state.pipeline, new HashMap<>(state.vertices),
                    indexType >= 0L ? state.index : null, (int)indexType,
                    signedInt(baseVertex, "base vertex"), exactInt(firstIndex, "first index"), exactInt(count, "draw count"),
                    exactInt(instanceCount, "instance count"), exactInt(firstInstance, "first instance"),
                    new ArrayList<>(state.textures.values()), new ArrayList<>(state.uniforms.values()),
                    state.viewport, state.scissor));
            drawCount++;
        }

        private S3PackageRenderPlan finish() {
            if (active != null) {
                if (!diagnostic) throw fail("render pass interval is open");
                warn(null, "render pass interval is open; closing diagnostic state");
                active = null;
            }
            if (passes.isEmpty() && !diagnostic) throw fail("render pass facts are unavailable");
            if (view == null || !view.complete()) {
                if (!diagnostic) throw fail("view matrix facts are unavailable");
                warn(null, "view matrix facts are unavailable; using identity diagnostic view");
                float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
                view = new SemanticViewState(MatrixLayout.COLUMN_MAJOR, identity, identity,
                        0.0, 0.0, 0.0, 0.0f, 0.0f, 100.0f);
            }
            if (!present || presentNanos <= 0L || presentWidth <= 0 || presentHeight <= 0) {
                if (!diagnostic) throw fail("present event is unavailable or has no source timestamp");
                warn(null, "present event is unavailable; using a bounded 1x1 diagnostic target");
                present = true;
                presentNanos = System.nanoTime();
                presentWidth = 1;
                presentHeight = 1;
            }
            for (Pass pass : passes) {
                if (!inside(presentWidth, presentHeight, pass.facts().x(), pass.facts().y(),
                        pass.facts().width(), pass.facts().height())) {
                    if (!diagnostic) throw fail("render pass extent exceeds the presented target");
                    warn(null, "render pass extent exceeds the presented target; pass retained for diagnostics");
                }
            }
            for (Operation operation : operations) {
                if (operation instanceof Draw draw && !inside(presentWidth, presentHeight,
                        draw.viewport().x(), draw.viewport().y(), draw.viewport().width(), draw.viewport().height())) {
                    if (!diagnostic) throw fail("draw viewport exceeds the presented target");
                    warn(null, "draw viewport exceeds the presented target; draw retained for diagnostics");
                }
            }
            return new S3PackageRenderPlan(source, passes, operations, view, shaderSources, textureDescriptions,
                    environment, true, presentNanos, presentWidth, presentHeight, drawCount, diagnostic,
                    diagnosticWarnings);
        }

        private void warn(SemanticEventType type, String reason) {
            if (diagnosticWarnings.size() >= 512) return;
            String message = (type == null ? "package" : type.name()) + ": " + reason;
            diagnosticWarnings.add(message);
        }

        private PassState state(long passId) {
            PassState value = states.get(passId);
            if (value == null) throw fail("event references unknown pass " + passId);
            return value;
        }

        private void requireColorTarget(SemanticRenderPassFacts facts, long target) {
            if (facts == null || target <= 0L) throw fail("color clear has no active target");
            for (long attachment : facts.colorAttachmentIds()) {
                if (attachment == target || viewToTexture.getOrDefault(attachment, 0L) == target) return;
            }
            throw fail("color clear targets a texture outside the active pass");
        }

        private void requireDepthTarget(SemanticRenderPassFacts facts, long target) {
            if (facts == null || target <= 0L) throw fail("depth clear has no active target");
            long attachment = facts.depthAttachmentId();
            if (attachment == target || viewToTexture.getOrDefault(attachment, 0L) == target) return;
            throw fail("depth clear targets a texture outside the active pass");
        }

        private SemanticTextureDescription requireStandaloneTarget(long target, boolean color) {
            if (target <= 0L) throw fail((color ? "color" : "depth") + " clear target is missing");
            long textureId = viewToTexture.getOrDefault(target, target);
            SemanticTextureDescription description = textureDescriptions.get(target);
            if (description == null) description = textureDescriptions.get(textureId);
            if (description == null || !description.complete()) {
                throw fail((color ? "color" : "depth") + " clear target description is unavailable");
            }
            boolean correctAspect = color ? "COLOR".equals(description.aspect())
                    : "DEPTH".equals(description.aspect()) || "DEPTH_STENCIL".equals(description.aspect());
            if (!correctAspect) throw fail((color ? "color" : "depth") + " clear target aspect is invalid");
            return description;
        }

        private static boolean inside(int targetWidth, int targetHeight, int x, int y, int width, int height) {
            return x >= 0 && y >= 0 && width >= 0 && height >= 0
                    && (long) x + width <= targetWidth && (long) y + height <= targetHeight;
        }

        private static float[] parseColor(String encoded) {
            String value = encoded.startsWith("color=") ? encoded.substring(6) : encoded;
            String[] parts = value.split(":", -1);
            if (parts.length != 4) throw fail("color clear has invalid component count");
            float[] result = new float[4];
            try {
                for (int index = 0; index < result.length; index++) result[index] = Float.parseFloat(parts[index]);
            } catch (RuntimeException invalid) {
                throw fail("color clear has invalid component");
            }
            for (float component : result) if (!Float.isFinite(component)) throw fail("color clear is non-finite");
            return result;
        }

        private static int[] parseRegion(String encoded) {
            String[] parts = encoded.split(":", -1);
            if (parts.length != 4) throw fail("clear region has invalid component count");
            int[] result = new int[4];
            try {
                for (int index = 0; index < result.length; index++) result[index] = Integer.parseInt(parts[index]);
            } catch (RuntimeException invalid) {
                throw fail("clear region is invalid");
            }
            if (result[0] < 0 || result[1] < 0 || result[2] < 0 || result[3] < 0) throw fail("clear region is negative");
            return result;
        }

        private static int positiveInt(long value, String label) {
            if (value <= 0L || value > Integer.MAX_VALUE) throw fail(label + " is invalid");
            return (int)value;
        }

        private static int nonNegativeInt(long value, String label) {
            if (value < 0L || value > Integer.MAX_VALUE) throw fail(label + " is invalid");
            return (int)value;
        }

        private static int exactInt(long value, String label) {
            if (value < 0L || value > Integer.MAX_VALUE) throw fail(label + " is outside the bounded backend");
            return (int)value;
        }

        private static int signedInt(long value, String label) {
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw fail(label + " is outside the bounded backend");
            }
            return (int)value;
        }

        private static IllegalStateException fail(String message) {
            return new IllegalStateException("S3 render input unavailable: " + message);
        }
    }

    private static IllegalStateException fail(String message) {
        return new IllegalStateException("S3 render input unavailable: " + message);
    }
}
