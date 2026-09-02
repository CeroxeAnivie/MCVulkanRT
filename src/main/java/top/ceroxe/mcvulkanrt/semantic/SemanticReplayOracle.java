package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;

/**
 * Independent, parameter-level replay oracle for one immutable package.
 *
 * <p>This deliberately does not call {@link SemanticFramePackage#complete()}
 * or reuse the package digest.  It walks the raw event stream and proves the
 * command interval, binding state, decoded child draws, resource generations,
 * shader links, and attachment checkpoints from scratch.</p>
 */
public final class SemanticReplayOracle {
    /** Hard bound for UV reads performed by the reverse oracle. */
    private static final long MAX_UV_VERTICES = SemanticEventArena.MAX_EVENTS;
    private SemanticReplayOracle() {
    }

    public static Result verify(SemanticFramePackage packageValue) {
        if (packageValue == null) return Result.failure("package is null");
        final State state = new State();
        final long[] digest = {0x243F6A8885A308D3L};
        final long[] sourceDigest = {0xD6E8FEB86659FD93L};
        final SemanticSourceWitness.Recorder replayedSource = new SemanticSourceWitness.Recorder();
        packageValue.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> {
            replayedSource.record(type, a, b, c, d, e, f, g, ref0, ref1);
            if (state.failure != null) return;
            if (state.submitSeen) state.fail("event follows terminal submit");
            digest[0] = mix(digest[0] ^ type.ordinal());
            digest[0] = mix(digest[0] ^ a);
            digest[0] = mix(digest[0] ^ b);
            digest[0] = mix(digest[0] ^ c);
            digest[0] = mix(digest[0] ^ d);
            digest[0] = mix(digest[0] ^ e);
            digest[0] = mix(digest[0] ^ f);
            digest[0] = mix(digest[0] ^ g);
            digest[0] = mix(digest[0] ^ refDigest(ref0));
            digest[0] = mix(digest[0] ^ refDigest(ref1));
            // The capture-side recorder snapshots immediately before the
            // SOURCE_WITNESS marker and before the terminal SUBMIT event.
            // Exclude both protocol events so the independent digest/count
            // describes exactly the same prefix.
            if (type != SemanticEventType.SOURCE_WITNESS && type != SemanticEventType.SUBMIT) {
                sourceDigest[0] = mix(sourceDigest[0] ^ type.ordinal());
                sourceDigest[0] = mix(sourceDigest[0] ^ a);
                sourceDigest[0] = mix(sourceDigest[0] ^ b);
                sourceDigest[0] = mix(sourceDigest[0] ^ c);
                sourceDigest[0] = mix(sourceDigest[0] ^ d);
                sourceDigest[0] = mix(sourceDigest[0] ^ e);
                sourceDigest[0] = mix(sourceDigest[0] ^ f);
                sourceDigest[0] = mix(sourceDigest[0] ^ g);
                sourceDigest[0] = mix(sourceDigest[0] ^ sourceRefDigest(ref0));
                sourceDigest[0] = mix(sourceDigest[0] ^ sourceRefDigest(ref1));
            }
            state.events++;
            switch (type) {
                case RESOURCE_GENERATION -> {
                    Long previous = state.resourceGenerations.get(a);
                    if (a <= 0L || b < 0L || state.closedResources.contains(a)
                            || previous != null && b < previous) {
                        state.fail("resource generation is missing or regressed");
                    } else {
                        state.generations.add(a);
                        state.resourceGenerations.put(a, b);
                        SemanticOwnedRange initial = state.pendingInitialBuffers.remove(a);
                        if (initial != null && b > 0L) {
                            SemanticBufferRange range = new SemanticBufferRange(a, initial.range().offset(),
                                    initial.range().length(), b);
                            rememberOwnedRange(state, new SemanticOwnedRange(range, initial.lease()));
                        }
                    }
                }
                case BUFFER_CREATE -> {
                    if (a <= 0L || c < 0L || state.closedResources.contains(a)) {
                        state.fail("buffer creation facts are incomplete");
                    } else if (ref0 instanceof NativeReadLease lease) {
                        if (!lease.readable() || lease.length() <= 0L) {
                            state.fail("buffer creation payload is not owned");
                        } else {
                            state.pendingInitialBuffers.put(a, new SemanticOwnedRange(
                                    new SemanticBufferRange(a, 0L, Math.min(c, lease.length()), 0L), lease));
                            state.initializedResources.add(a);
                        }
                    }
                }
                case TRANSIENT_UPLOAD -> {
                    NativeReadLease[] payloads = ref1 instanceof NativeReadLease[] values ? values : null;
                    if (payloads == null) {
                        state.fail("transient upload payloads are unavailable");
                    } else if (ref0 instanceof SemanticBufferRange destination) {
                        if (payloads.length == 0 || destination.length() <= 0L
                                || !rangeGenerationKnownOrConsistent(state, destination)
                                || !payloads[0].readable()) {
                            state.fail("transient upload destination ownership is incomplete");
                        } else {
                            rememberOwnedRange(state, new SemanticOwnedRange(
                                    new SemanticBufferRange(destination.bufferId(), destination.offset(),
                                            Math.min(destination.length(), payloads[0].length()), destination.generation()),
                                    payloads[0]));
                        }
                    } else if (ref0 instanceof SemanticBufferRange[] destinations) {
                        if (destinations.length != payloads.length) {
                            state.fail("transient multi-upload cardinality mismatch");
                        } else {
                            for (int index = 0; index < destinations.length; index++) {
                                SemanticBufferRange destination = destinations[index];
                                NativeReadLease payload = payloads[index];
                                if (destination == null || payload == null || destination.length() <= 0L
                                        || !rangeGenerationKnownOrConsistent(state, destination)
                                        || !payload.readable()) {
                                    state.fail("transient multi-upload destination ownership is incomplete");
                                    break;
                                }
                                rememberOwnedRange(state, new SemanticOwnedRange(
                                        new SemanticBufferRange(destination.bufferId(), destination.offset(),
                                                Math.min(destination.length(), payload.length()), destination.generation()),
                                        payload));
                            }
                        }
                    } else {
                        state.fail("transient upload destinations are unavailable");
                    }
                }
                case TEXTURE_CREATE -> {
                    if (a <= 0L || state.createdResources.contains(a) || state.closedResources.contains(a)
                            || !(ref0 instanceof SemanticTextureDescription description) || !description.complete()) {
                        state.fail("texture allocation facts are incomplete");
                    } else {
                        state.createdResources.add(a);
                        state.textureDescriptions.put(a, description);
                    }
                }
                case TEXTURE_VIEW_CREATE -> {
                    SemanticTextureDescription parent = state.textureDescriptions.get(b);
                    if (parent == null && ref0 instanceof SemanticTextureDescription description) parent = description;
                    if (a <= 0L || b <= 0L || c < 0L || d <= 0L || state.createdResources.contains(a)
                            || state.closedResources.contains(a) || state.closedResources.contains(b)
                            || parent == null || c >= parent.mipLevels() || c + d > parent.mipLevels()) {
                        state.fail("texture view facts are incomplete");
                    } else {
                        state.createdResources.add(a);
                        state.textureViews.put(a, new TextureViewFact(b, c, d));
                    }
                }
                case PIPELINE_PREPARE -> {
                    if (!(ref0 instanceof SemanticPipelineFacts facts) || !facts.complete()
                            || a <= 0L || b <= 0L || state.closedResources.contains(a)) {
                        state.fail("pipeline fixed-function facts are incomplete");
                    } else {
                        state.pipelineFacts.put(a, facts);
                        state.pipelinePrograms.put(a, b);
                    }
                }
                case SAMPLER_CREATE -> {
                    if (a <= 0L || state.closedResources.contains(a) || !(ref0 instanceof String description)) {
                        state.fail("sampler facts are incomplete");
                    } else {
                        state.samplerCreationFactsPresent = true;
                        // The neutral capture string is ADDRESS_U/ADDRESS_V/MIN/MAG.
                        // Partial content is only safe with nearest filtering;
                        // linear filtering could read an unowned neighbour.
                        state.nearestSamplers.put(a, description.endsWith("/NEAREST/NEAREST"));
                        state.samplerDescriptions.put(a, description);
                    }
                }
                case ATTACHMENT_CHECKPOINT -> {
                    SemanticAttachmentFacts attachmentFact = ref0 instanceof SemanticAttachmentFacts value ? value : null;
                    boolean attachedToPass = state.passDepth == 1 && state.activeAttachmentIds.contains(a)
                            && attachmentFact != null && attachmentFact.passId() == state.activePassId;
                    if (a <= 0L || b <= 0L || c == 0L || attachmentFact == null
                            || !attachmentFact.complete() || attachmentFact.contentFingerprint() == 0L
                            || attachmentFact.writeDigest() == 0L || attachmentFact.writeCount() <= 0L
                            || attachmentFact.resourceId() != a || attachmentFact.generation() != b
                            || attachmentFact.passId() != d || !attachedToPass
                            || !resourceGenerationMatches(state, a, b)) {
                        state.fail("attachment checkpoint content witness is incomplete"
                                + ":resource=" + a + ":generation=" + b + ":known=" + c
                                + ":pass=" + d + ":activePass=" + state.activePassId
                                + ":passDepth=" + state.passDepth + ":activeAttachments="
                                + state.activeAttachmentIds + ":expected=" + state.activeExpectedCheckpointCount
                                + ":seen=" + state.activeCheckpointCount + ":canonical="
                                + (state.textureViews.get(a) == null ? a : state.textureViews.get(a).textureId())
                                + ":actualGeneration=" + state.resourceGenerations.get(
                                state.textureViews.get(a) == null ? a : state.textureViews.get(a).textureId())
                                + ":attached=" + state.activeAttachmentIds.contains(a)
                                + ":factPass=" + (attachmentFact == null ? 0L : attachmentFact.passId())
                                + ":fact=" + attachmentFact);
                    }
                    else {
                        state.attachmentCheckpoints++;
                        state.activeCheckpointCount++;
                        state.activeAttachmentIds.remove(a);
                        state.initializedResources.add(a);
                    }
                }
                case BUFFER_COPY -> {
                    SemanticBufferRange source = ref0 instanceof SemanticBufferRange value ? value : null;
                    SemanticCopyFacts copy = ref1 instanceof SemanticCopyFacts value ? value : null;
                    if (source == null || source.length() <= 0L || source.generation() <= 0L
                            || !rangeGenerationKnownOrConsistent(state, source)
                            || state.closedResources.contains(source.bufferId()) || copy == null
                            || copy.destination().length() <= 0L
                            || !rangeGenerationKnownOrConsistent(state, copy.destination())
                            || state.closedResources.contains(copy.destination().bufferId())
                            || !copy.sourceLease().readable()) {
                        state.fail("buffer copy ownership or range is incomplete"
                                + ":source=" + source + ":copy=" + copy
                                + ":sourceReadable=" + (copy != null && copy.sourceLease().readable())
                                + ":sourceGeneration=" + (source == null ? 0L : source.generation())
                                + ":knownGeneration=" + (source == null ? null : state.resourceGenerations.get(source.bufferId())));
                    } else {
                        rememberOwnedRange(state, new SemanticOwnedRange(copy.destination(), copy.sourceLease()));
                        state.resourceGenerations.put(copy.destination().bufferId(), copy.destination().generation());
                        state.initializedResources.add(copy.destination().bufferId());
                    }
                }
                case MAPPED_WRITE -> {
                    SemanticBufferRange range = ref0 instanceof SemanticBufferRange value ? value : null;
                    if (range == null || !(ref1 instanceof NativeReadLease lease) || !lease.readable()
                            || range.length() <= 0L || range.generation() <= 0L
                            || !rangeGenerationKnownOrConsistent(state, range)
                            || state.closedResources.contains(range.bufferId())) {
                        state.fail("mapped buffer ownership proof is incomplete");
                    } else {
                        rememberOwnedRange(state, new SemanticOwnedRange(range, lease));
                        state.resourceGenerations.put(range.bufferId(), range.generation());
                        state.initializedResources.add(range.bufferId());
                    }
                }
                case RENDER_PASS_BEGIN -> {
                    if (a <= 0L || state.passDepth != 0 || state.passIds.containsKey(a)
                            || !(ref0 instanceof SemanticRenderPassFacts passFacts)
                            || !passFacts.complete()) state.fail("render-pass facts are incomplete");
                    state.passDepth = 1;
                    state.activePassId = a;
                    state.activeCheckpointCount = 0L;
                    state.activeAttachmentIds.clear();
                    if (ref0 instanceof SemanticRenderPassFacts passFacts) {
                        for (long attachment : passFacts.colorAttachmentIds()) if (attachment > 0L) state.activeAttachmentIds.add(attachment);
                        if (passFacts.depthAttachmentId() > 0L) state.activeAttachmentIds.add(passFacts.depthAttachmentId());
                        state.activeExpectedCheckpointCount = state.activeAttachmentIds.size();
                        SemanticLoadOp[] colorLoads = passFacts.colorLoadOps();
                        long[] colors = passFacts.colorAttachmentIds();
                        for (int index = 0; index < colors.length; index++) {
                            if (colors[index] > 0L && colorLoads[index] == SemanticLoadOp.LOAD
                                    && state.createdResources.contains(colors[index])
                                    && !state.initializedResources.contains(colors[index])) {
                                state.fail("render-pass LOAD attachment has no prior content witness");
                            }
                        }
                        if (passFacts.depthAttachmentId() > 0L
                                && passFacts.depthLoadOp() == SemanticLoadOp.LOAD
                                && state.createdResources.contains(passFacts.depthAttachmentId())
                                && !state.initializedResources.contains(passFacts.depthAttachmentId())) {
                            state.fail("render-pass LOAD depth attachment has no prior content witness");
                        }
                    }
                    if (a > 0L) state.passIds.put(a, new DrawState());
                    state.passBegins++;
                }
                case RENDER_PASS_END -> {
                    if (state.passDepth != 1) state.fail("render pass ended without begin");
                    else if (state.activeCheckpointCount != state.activeExpectedCheckpointCount) {
                        state.fail("render pass attachment checkpoint count is incomplete");
                    }
                    state.passDepth = 0;
                    state.activePassId = 0L;
                    state.activeAttachmentIds.clear();
                    state.passEnds++;
                }
                case PIPELINE_BIND -> {
                    DrawState pass = state.passIds.get(a);
                    SemanticPipelineFacts pipelineFacts = state.pipelineFacts.get(b);
                    SemanticPipelineBindingFacts bindingFacts = ref1 instanceof SemanticPipelineBindingFacts value ? value : null;
                    SemanticPipelineFacts boundFacts = bindingFacts == null ? null : bindingFacts.pipeline();
                    SemanticShaderInterface boundShader = bindingFacts == null ? null : bindingFacts.shaderInterface();
                    if (pipelineFacts == null) pipelineFacts = boundFacts;
                    Long expectedProgram = state.pipelinePrograms.get(b);
                    SemanticShaderInterface linkedShader = state.linkedInterfaces.get(c);
                    if (pass == null || b <= 0L || c <= 0L || d == 0L || pipelineFacts == null
                            || !pipelineFacts.complete() || boundFacts == null
                            || boundFacts.stableHash() != pipelineFacts.stableHash()
                            || bindingFacts == null || !bindingFacts.complete()
                            || boundShader.fingerprint() != d
                            || expectedProgram != null && expectedProgram.longValue() != c
                            || linkedShader != null && linkedShader.fingerprint() != d) {
                        state.fail("pipeline binding has no linked shader ABI");
                    } else if (!(ref0 instanceof Long requiredMask) || requiredMask < 0L) {
                        state.fail("pipeline vertex layout is missing");
                    } else {
                        SemanticShaderSourceFacts vertexSource = state.shaderSources.get(
                                pipelineFacts.vertexShader() + "|VERTEX");
                        SemanticShaderSourceFacts fragmentSource = state.shaderSources.get(
                                pipelineFacts.fragmentShader() + "|FRAGMENT");
                        if (vertexSource != null && !vertexSource.source().equals(bindingFacts.vertexSource())
                                || fragmentSource != null && !fragmentSource.source().equals(bindingFacts.fragmentSource())) {
                            state.fail("pipeline binding source does not match captured shader source");
                            break;
                        }
                        pass.pipeline = true;
                        pass.requiredVertexMask = requiredMask;
                        pass.topology = pipelineFacts.topology();
                        pass.activeTextureUniforms = new HashSet<>(Arrays.asList(boundShader.uniformNames()));
                        state.pipelineBindings.add(new PipelineBindingProof(b, c, d));
                    }
                }
                case VERTEX_BIND -> {
                    DrawState pass = state.passIds.get(a);
                    if (pass == null || b < 0L || b >= Long.SIZE) {
                        state.fail("vertex binding range is incomplete");
                    } else {
                        long bit = 1L << b;
                        VertexBindingState binding = vertexBindingState(state, c, d, e, f, g, ref0);
                        if (binding != null) {
                            if (ref0 instanceof SemanticVertexBinding descriptor) {
                                for (SemanticOwnedRange witness : descriptor.witnessesView()) {
                                    if (witness != null && witness.complete()) rememberOwnedRange(state, witness);
                                }
                            }
                            if (ref0 instanceof SemanticOwnershipBinding ownership) {
                                for (SemanticOwnedRange witness : ownership.snapshot().segmentsView()) {
                                    if (witness != null && witness.complete()) rememberOwnedRange(state, witness);
                                }
                            }
                            boolean usedByPipeline = (pass.requiredVertexMask & bit) != 0L;
                            if (binding.length <= 0L || binding.generation < 0L
                                    || !rangeGenerationKnownOrConsistent(state, binding.bufferId, binding.generation)
                                    || usedByPipeline && !binding.declarationComplete()) {
                                state.fail("vertex binding range is incomplete"
                                        + ":buffer=" + binding.bufferId + ":offset=" + binding.offset
                                        + ":length=" + binding.length + ":generation=" + binding.generation
                                        + ":used=" + usedByPipeline + ":owned="
                                        + describeOwnedRanges(state, binding.bufferId));
                            } else {
                                pass.boundVertexMask |= bit;
                                pass.vertexBindings.put(b, binding);
                            }
                        } else if (c == 0L && ref0 == null) {
                            pass.boundVertexMask &= ~bit;
                            pass.vertexBindings.remove(b);
                        } else {
                            state.fail("vertex binding range is incomplete");
                        }
                    }
                }
                case INDEX_BIND -> {
                    DrawState pass = state.passIds.get(a);
                    if (pass == null || b <= 0L || c < 0L) {
                        state.fail("index binding is incomplete:pass=" + (pass != null)
                                + ":buffer=" + b + ":type=" + c);
                    } else if (ref0 instanceof SemanticOwnedRange owned) {
                        if (!owned.complete() || !rangeGenerationKnownOrConsistent(state, owned.range())) state.fail("index binding is incomplete:owned=" + owned + ":known=" + state.resourceGenerations.get(owned.range().bufferId()));
                        else {
                            pass.index = true;
                            pass.indexRange = owned;
                        }
                    } else if (ref0 instanceof SemanticOwnershipBinding binding) {
                        if (!binding.complete() || !rangeGenerationKnownOrConsistent(state, binding.declaredRange())) state.fail("index binding is incomplete:binding=" + binding + ":known=" + state.resourceGenerations.get(binding.declaredRange().bufferId()));
                        else {
                            pass.index = true;
                            pass.indexRange = binding;
                        }
                    } else if (ref0 instanceof SemanticOwnedRangeSet set) {
                        SemanticBufferRange range = set.declaredRange();
                        if (!set.complete() || range.length() <= 0L || range.generation() <= 0L
                                || !rangeGenerationKnownOrConsistent(state, range)) {
                            state.fail("index binding is incomplete:set=" + set + ":known=" + state.resourceGenerations.get(range.bufferId()));
                        } else {
                            pass.index = true;
                            pass.indexRange = set;
                        }
                    } else if (ref0 == null && d == 0L && e > 0L && f > 0L) {
                        SemanticBufferRange range = new SemanticBufferRange(b, 0L, e, f);
                        if (!rangeGenerationKnownOrConsistent(state, range)
                                || state.closedResources.contains(b) || !ownsRange(state, range)) {
                            state.fail("index binding primitive range is not owned:buffer=" + b
                                    + ":length=" + e + ":generation=" + f);
                        } else {
                            pass.index = true;
                            pass.indexRange = new SemanticOwnedRange(range, NativeReadLease.emptyOwned());
                        }
                    } else {
                        state.fail("index binding is incomplete:ref0=" + ref0 + ":class=" + (ref0 == null ? "null" : ref0.getClass().getName()));
                    }
                }
                case UNIFORM_BIND, DYNAMIC_UNIFORM -> {
                    DrawState pass = state.passIds.get(a);
                    if (pass == null) state.fail("uniform binding is outside a render pass");
                    else if (type == SemanticEventType.DYNAMIC_UNIFORM
                            && ref0 instanceof String name && e > 0L && f >= 0L && g > 0L && b > 0L
                            && (ref1 == null || ref1 instanceof NativeReadLease)) {
                        SemanticBufferRange range = new SemanticBufferRange(e, f, b, g);
                        NativeReadLease lease = ref1 instanceof NativeReadLease value ? value : null;
                        if (!rangeGenerationKnownOrConsistent(state, range)
                                || state.closedResources.contains(e)
                                || lease != null && (!lease.readable() || lease.contentFingerprint() == 0L || lease.length() < b)
                                || !ownsRange(state, range)) {
                            state.fail("dynamic uniform range is not owned");
                        } else {
                            pass.uniform = true;
                            pass.uniformResources.add(e);
                            SemanticDeferredUniform deferred = pass.pendingUniforms.remove(name);
                            if (deferred != null && (deferred.bufferId() != e || deferred.length() != b)) {
                                state.fail("dynamic uniform did not resolve its backing declaration");
                            }
                        }
                    }
                    else if (ref1 instanceof SemanticOwnedRangeSet set) {
                        SemanticBufferRange range = set.declaredRange();
                        boolean complete = set.complete() && set.coversDeclaredRange() && range.length() > 0L
                                && range.generation() > 0L && rangeGenerationKnownOrConsistent(state, range);
                        if (!complete) {
                            if (type == SemanticEventType.UNIFORM_BIND && ref0 instanceof String name
                                    && range.bufferId() > 0L && range.length() > 0L && range.generation() > 0L) {
                                // A GpuBuffer uniform declaration is an
                                // envelope. Its ownership may legitimately
                                // be superseded by a later dynamic slice
                                // before the draw. Keep the declaration
                                // pending so that dynamicUniform can replace
                                // it with a current-generation witness;
                                // unresolved declarations still fail at the
                                // draw boundary.
                                pass.uniform = true;
                                pass.uniformResources.add(range.bufferId());
                                pass.pendingUniforms.put(name,
                                        new SemanticDeferredUniform(range.bufferId(), range.length(), range.generation()));
                            } else {
                                state.fail("uniform range generation is incomplete"
                                        + ":buffer=" + range.bufferId() + ":offset=" + range.offset()
                                        + ":length=" + range.length() + ":generation=" + range.generation()
                                        + ":segments=" + rangeSetDescription(set));
                            }
                        } else {
                            // A range-set is an immutable G2 ownership witness
                            // captured at bind time.  Carry its segments into
                            // the ordered worker state so later dynamic binds
                            // and draw-time resource checks can use the same
                            // proof without requiring a duplicate write event
                            // in this package.
                            for (SemanticOwnedRange segment : set.segmentsView()) rememberOwnedRange(state, segment);
                            pass.uniform = true;
                            pass.uniformResources.add(range.bufferId());
                            if (type == SemanticEventType.DYNAMIC_UNIFORM && ref0 instanceof String name) {
                                SemanticDeferredUniform deferred = pass.pendingUniforms.remove(name);
                                if (deferred != null && (deferred.bufferId() != range.bufferId()
                                        || deferred.length() != range.length())) {
                                    state.fail("dynamic uniform did not resolve its backing declaration");
                                }
                            }
                        }
                    } else if (ref1 instanceof SemanticOwnershipBinding binding) {
                        SemanticBufferRange range = binding.declaredRange();
                        boolean complete = binding.complete() && binding.covers(range.offset(), range.length())
                                && range.length() > 0L && range.generation() > 0L
                                && rangeGenerationKnownOrConsistent(state, range);
                        if (!complete) {
                            if (type == SemanticEventType.UNIFORM_BIND && ref0 instanceof String name
                                    && range.bufferId() > 0L && range.length() > 0L && range.generation() > 0L) {
                                pass.uniform = true;
                                pass.uniformResources.add(range.bufferId());
                                pass.pendingUniforms.put(name,
                                        new SemanticDeferredUniform(range.bufferId(), range.length(), range.generation()));
                            } else {
                                state.fail("uniform range generation is incomplete");
                            }
                        } else {
                            // Binding snapshots are equally authoritative for
                            // historical resources whose write event belongs
                            // to an earlier package.  Register only complete
                            // segments after validating the declared envelope.
                            for (SemanticOwnedRange segment : binding.snapshot().segmentsView()) {
                                if (segment != null && segment.complete()) rememberOwnedRange(state, segment);
                            }
                            pass.uniform = true;
                            pass.uniformResources.add(range.bufferId());
                            if (type == SemanticEventType.DYNAMIC_UNIFORM && ref0 instanceof String name) {
                                SemanticDeferredUniform deferred = pass.pendingUniforms.remove(name);
                                if (deferred != null && (deferred.bufferId() != range.bufferId()
                                        || deferred.length() != range.length())) {
                                    state.fail("dynamic uniform did not resolve its backing declaration");
                                }
                            }
                        }
                    } else if (ref1 instanceof SemanticOwnedRange owned) {
                        SemanticBufferRange range = owned.range();
                        boolean complete = owned.complete() && range.length() > 0L && range.generation() > 0L
                                && rangeGenerationKnownOrConsistent(state, range);
                        if (!complete) {
                            if (type == SemanticEventType.UNIFORM_BIND && ref0 instanceof String name
                                    && range.bufferId() > 0L && range.length() > 0L && range.generation() > 0L) {
                                pass.uniform = true;
                                pass.uniformResources.add(range.bufferId());
                                pass.pendingUniforms.put(name,
                                        new SemanticDeferredUniform(range.bufferId(), range.length(), range.generation()));
                            } else {
                                state.fail("uniform range generation is incomplete"
                                        + ":buffer=" + range.bufferId() + ":offset=" + range.offset()
                                        + ":length=" + range.length() + ":generation=" + range.generation());
                            }
                        } else {
                            rememberOwnedRange(state, owned);
                            pass.uniform = true;
                            pass.uniformResources.add(range.bufferId());
                            if (type == SemanticEventType.DYNAMIC_UNIFORM && ref0 instanceof String name) {
                                SemanticDeferredUniform deferred = pass.pendingUniforms.remove(name);
                                if (deferred != null && (deferred.bufferId() != range.bufferId()
                                        || deferred.length() != range.length())) {
                                    state.fail("dynamic uniform did not resolve its backing declaration");
                                }
                            }
                        }
                    } else if (ref1 instanceof SemanticDeferredUniform deferred
                            && ref0 instanceof String name && type == SemanticEventType.UNIFORM_BIND) {
                        pass.uniform = true;
                        pass.uniformResources.add(deferred.bufferId());
                        pass.pendingUniforms.put(name, deferred);
                    } else if (type == SemanticEventType.DYNAMIC_UNIFORM
                            && "NO_OP_UNIFORM".equals(ref1)) {
                        pass.uniform = true;
                    } else if (type == SemanticEventType.DYNAMIC_UNIFORM) {
                        state.fail("dynamic uniform range is missing");
                    } else {
                        pass.uniform = true;
                    }
                }
                case TEXTURE_BIND -> {
                    DrawState pass = state.passIds.get(a);
                    // GlRenderPass.bindTexture(name, null, null) removes a
                    // sampler binding.  It is a real ordered API fact, not a
                    // malformed texture input, and must clear the previous
                    // name/resource association before the next draw.
                    if (pass != null && b == 0L && c == 0L && ref1 == null && ref0 instanceof String name) {
                        Long previous = pass.textureNames.remove(name);
                        if (previous != null) pass.textureResources.remove(previous);
                        pass.textureInputs.remove(previous);
                        pass.texture = !pass.textureNames.isEmpty();
                    } else if (pass == null || b <= 0L || c <= 0L
                            || state.closedResources.contains(b) || state.closedResources.contains(c)
                            || !(ref1 instanceof SemanticTextureInput texture) || !texture.complete()
                            || !(ref0 instanceof String name) || texture.resourceId() != b
                            || !state.samplerDescriptions.containsKey(c)
                            && !state.resourceGenerations.containsKey(c)
                            || state.textureViews.containsKey(b)
                            && !textureViewGenerationMatches(state, b, texture)
                            || !textureResourceGenerationMatches(state, b, texture)) {
                        state.fail("texture/sampler binding is incomplete");
                    }
                    else {
                        Long previous = pass.textureNames.put(name, texture.resourceId());
                        if (previous != null && previous.longValue() != texture.resourceId()) {
                            pass.textureResources.remove(previous);
                            pass.textureInputs.remove(previous);
                        }
                        pass.texture = true;
                        pass.textureResources.add(texture.resourceId());
                        pass.textureInputs.put(texture.resourceId(), new TextureBinding(texture, c, name));
                    }
                }
                case DIRECT_DRAW -> {
                    DrawState pass = state.passIds.get(a);
                    // OpenGL permits a zero-element draw as a valid no-op.  It
                    // is still part of the ordered command stream, but it does
                    // not read vertex/index payloads and therefore must not be
                    // rejected as an incomplete input range.  Negative counts
                    // remain invalid because the physical relay rejects them.
                    boolean indexed = e >= 0L;
                    boolean pipelineMissing = pass != null && !pass.pipeline;
                    long missingVertexMask = pass == null ? 0L : pass.requiredVertexMask & ~pass.boundVertexMask;
                    boolean deadBindings = pass != null && !pass.bindingsLive(state);
                    boolean pendingUniforms = pass != null && !pass.pendingUniforms.isEmpty();
                    boolean indexMissing = pass != null && indexed && !pass.index;
                    boolean vertexCoverageMissing = pass != null && !indexed
                            && !validateVertexCoverage(state, pass, b, d, f, g);
                    if (pass == null || d < 0L || f < 0L || g < 0L || (d > 0L && (pipelineMissing
                            || missingVertexMask != 0L || deadBindings || pendingUniforms
                            || indexMissing || vertexCoverageMissing))) {
                        state.fail("direct draw has incomplete bound state"
                                + ":pass=" + (pass != null) + ":pipelineMissing=" + pipelineMissing
                                + ":missingVertexMask=" + Long.toUnsignedString(missingVertexMask)
                                + ":deadBindings=" + deadBindings + ":pendingUniforms="
                                + (pass == null ? "<none>" : pass.pendingUniforms.keySet())
                                + ":indexMissing=" + indexMissing
                                + ":vertexCoverageMissing=" + vertexCoverageMissing
                                + ":baseVertex=" + b + ":firstIndex=" + c + ":count=" + d
                                + ":indexType=" + e + ":instanceCount=" + f + ":firstInstance=" + g
                                + ":vertexBindings=" + (pass == null ? "<none>"
                                : vertexBindingsDescription(state, pass, b, d, f, g)));
                    } else {
                        if (d > 0L) {
                            if (indexed && !validateIndexedVertexCoverage(state, pass, b, e, c, d, f, g)) {
                                boolean indexBytes = validateIndexCoverage(pass.indexRange, e, c, d);
                                state.fail((indexBytes ? "direct draw indexed vertex range is not covered"
                                        : "direct draw index bytes are not covered")
                                        + ":baseVertex=" + b + ":firstIndex=" + c + ":count=" + d
                                        + ":indexType=" + e + ":indexBinding=" + indexRangeDescription(pass.indexRange)
                                        + ":indexedGap=" + indexedVertexGapDescription(state, pass, b, e, c, d, f, g)
                                        + ":vertexBindings=" + vertexBindingsDescription(state, pass, b, d, f, g));
                            }
                            if (!validateTextureCoverage(state, pass, b, c, d, e, f, g)) {
                                state.fail("direct draw texture footprint is outside owned content");
                            }
                            state.draws++;
                        }
                    }
                }
                case MULTI_DRAW -> {
                    DrawState pass = state.passIds.get(a);
                    if (pass == null || b < 0L || (b > 0L && (!pass.pipeline
                            || (pass.requiredVertexMask & ~pass.boundVertexMask) != 0L))
                            || !(ref0 instanceof SemanticMultiDrawPayload multi)
                            || multi.counts().length != b
                            || !multiChildrenValid(multi, c >= 0L)
                            || (b > 0L && (!pass.bindingsLive(state) || !pass.pendingUniforms.isEmpty()
                            || c < 0L && !validateMultiVertexCoverage(state, pass, multi)))) {
                        state.fail("multi-draw children are incomplete");
                    } else {
                        if (b > 0L) {
                            if (c >= 0L && !pass.index) state.fail("indexed multi-draw has no index binding");
                            if (c >= 0L && !validateMultiIndexCoverage(pass.indexRange, multi, c)) {
                                state.fail("multi-draw child index range is not covered by owned content");
                            } else if (c >= 0L && !validateMultiIndexedVertexCoverage(state, pass, multi, c)) {
                                state.fail("multi-draw child vertex range is not covered by owned content");
                            }
                            if (!validateMultiTextureCoverage(state, pass, multi, c >= 0L)) {
                                state.fail("multi-draw texture footprint is outside owned content");
                            }
                            state.draws += b;
                        }
                    }
                }
                case INDIRECT_DRAW -> {
                    DrawState pass = state.passIds.get(a);
                    long[] decoded = ref0 instanceof long[] values ? values : null;
                    if (pass == null || b < 0L || d < 0L || decoded == null
                            || decoded.length != d * 4L && decoded.length != d * 5L
                            || d > 0L && (!pass.pipeline
                            || (pass.requiredVertexMask & ~pass.boundVertexMask) != 0L || b <= 0L
                            || !pass.bindingsLive(state) || !pass.pendingUniforms.isEmpty()
                            || c < 0L && !validateIndirectVertexCoverage(state, pass, decoded, d))) {
                        state.fail("indirect command children are incomplete");
                    } else {
                        if (d > 0L && c >= 0L && !pass.index) {
                            state.fail("indexed indirect draw has no index binding");
                        } else if (d > 0L && !validateIndirectIndexCoverage(pass.indexRange, decoded, d, c)) {
                            state.fail("indirect child index range is not covered by owned content");
                        } else if (d > 0L && c >= 0L && !validateIndirectIndexedVertexCoverage(state, pass, decoded, d, c)) {
                            state.fail("indirect child vertex range is not covered by owned content");
                        } else if (d > 0L && !validateIndirectTextureCoverage(state, pass, decoded,
                                Math.toIntExact(d), c >= 0L)) {
                            state.fail("indirect texture footprint is outside owned content");
                        } else if (d > 0L) state.draws += d;
                    }
                }
                case VIEW_MATRIX -> {
                    if (!(ref0 instanceof SemanticViewState view) || !view.complete()) {
                        state.fail("view/projection facts are incomplete");
                    } else state.view = true;
                }
                case ENVIRONMENT -> {
                    if (!(ref0 instanceof SemanticEnvironmentState environment) || !environment.complete()) {
                        state.fail("fog/environment facts are incomplete");
                    } else state.environment = true;
                }
                case VIEWPORT -> {
                    if (c <= 0L || d <= 0L) state.fail("viewport facts are incomplete");
                    else state.viewport = true;
                }
                case SCISSOR -> {
                    if (state.passDepth != 1 || b < 0L || b > 1L
                            || !(ref0 instanceof SemanticScissorFacts scissor) || !scissor.complete()
                            || scissor.enabled() != (b != 0L) || scissor.x() != c || scissor.y() != d
                            || scissor.width() != e || scissor.height() != f) {
                        state.fail("scissor facts are incomplete");
                    }
                }
                case PRESENT -> {
                    if (a <= 0L || b <= 0L || c <= 0L) state.fail("present facts are incomplete");
                    state.presents++;
                }
                case SUBMIT -> {
                    state.submits++;
                    state.submitSeen = true;
                }
                case SUBMIT_BOUNDARY -> {
                    if (a < 0L) state.fail("physical submit boundary is invalid");
                    state.submitBoundaries++;
                }
                case WORLD_BEGIN -> state.worldBegins++;
                case WORLD_END -> state.worldEnds++;
                case SHADER_PREPARE -> {
                    if (c == 1L && a > 0L && ref0 instanceof SemanticShaderInterface shader
                            && shader.complete() && shader.fingerprint() != 0L) {
                        state.linkedPrograms.add(a);
                        state.linkedInterfaces.put(a, shader);
                    } else if (c == 1L) {
                        state.fail("linked shader ABI reflection is incomplete");
                    } else if (c == 0L && a >= 0L && ref0 instanceof SemanticShaderSourceFacts source
                            && source.complete()) {
                        String key = source.shaderId() + "|" + source.stage();
                        SemanticShaderSourceFacts previous = state.shaderSources.putIfAbsent(key, source);
                        if (previous != null && previous.stableHash() != source.stableHash()) {
                            state.fail("shader source facts changed within one package");
                        }
                    } else if (c == 0L) {
                        state.fail("shader source facts are incomplete");
                    } else {
                        state.fail("shader prepare kind is invalid");
                    }
                }
                case TEXTURE_WRITE, TEXTURE_WRITE_NATIVE_IMAGE -> {
                    SemanticTextureWriteFacts write = ref0 instanceof SemanticTextureWriteFacts value ? value : null;
                    SemanticTextureDescription description = state.textureDescriptions.get(a);
                    boolean boundsValid = description != null
                            ? write != null && validTextureRegion(description, (int)b, (int)c,
                            write.x(), write.y(), write.width(), write.height())
                            : write != null && validTextureRegion(write, (int)b, (int)c);
                    long blockSize = description != null ? description.blockSize()
                            : write == null ? 0L : write.blockSize();
                    if (state.closedResources.contains(a)
                            || !(ref1 instanceof NativeReadLease lease) || !lease.readable() || lease.contentFingerprint() == 0L
                            || write == null || !write.complete() || ((int)(d >> 32)) != write.x()
                            || ((int)d) != write.y() || !boundsValid || blockSize <= 0L
                            || lease.length() < (long)write.width() * write.height() * blockSize) {
                        state.fail("texture write payload is not owned");
                    } else {
                        state.initializedResources.add(a);
                    }
                }
                case BUFFER_WRITE -> {
                    if (!(ref1 instanceof SemanticOwnedRange owned) || !owned.complete()
                            || !rangeGenerationKnownOrConsistent(state, owned.range())
                            || state.closedResources.contains(owned.range().bufferId())) {
                        state.fail("buffer write ownership proof is incomplete");
                    } else {
                        rememberOwnedRange(state, owned);
                        state.resourceGenerations.put(owned.range().bufferId(), owned.range().generation());
                        state.initializedResources.add(owned.range().bufferId());
                    }
                }
                case BUFFER_TO_TEXTURE_COPY, TEXTURE_TO_BUFFER_COPY, TEXTURE_COPY -> {
                    if (!(ref0 instanceof SemanticTextureCopyFacts copy) || !copy.complete()) {
                        state.fail("texture copy dependency facts are incomplete");
                    } else if (!validateTextureCopyBounds(state, copy)) {
                        state.fail("texture copy rectangle is outside allocation");
                    } else if (copy.destinationBufferRange() != null
                            && state.closedResources.contains(copy.destinationBufferRange().bufferId())) {
                        state.fail("texture copy destination resource is closed");
                    } else {
                        state.initializedResources.add(copy.destinationResourceId());
                    }
                }
                case RESOURCE_CLOSE -> {
                    if (a <= 0L) state.fail("resource close has no resource identity");
                    else if (!state.closedResources.add(a)) state.fail("resource was closed more than once");
                }
                case RESOURCE_CONTENT_WITNESS -> {
                    TextureViewFact view = state.textureViews.get(a);
                    long canonical = d > 0L ? d : view == null ? a : view.textureId();
                    Long actualGeneration = state.resourceGenerations.get(canonical);
                    if (a <= 0L || b <= 0L || c == 0L || state.closedResources.contains(a)
                            || canonical <= 0L
                            || !(ref0 instanceof SemanticContentWitness witness)
                            || !witness.complete() || witness.resourceId() != a
                            || witness.generation() != b || witness.contentFingerprint() != c
                            || actualGeneration != null && actualGeneration.longValue() != b) {
                        state.fail("resource content witness is incomplete");
                    } else {
                        if (canonical != a) state.textureViews.put(a, new TextureViewFact(canonical, 0L, 1L));
                        state.resourceGenerations.put(canonical, b);
                        state.initializedResources.add(a);
                        state.initializedResources.add(canonical);
                    }
                }
                case SOURCE_WITNESS -> {
                    if (!(ref0 instanceof SemanticSourceWitness witness) || !witness.complete()
                            || witness.eventCount() != a || witness.drawCount() != b
                            || witness.attachmentCount() != c || witness.digest() != d) {
                        state.fail("independent source witness is incomplete");
                    } else {
                        state.sourceWitness = witness;
                    }
                }
                case REJECTION -> state.fail("package contains rejection event");
                default -> {
                }
            }
        });
        if (state.failure == null) {
            if (state.passDepth != 0 || state.passBegins != state.passEnds) {
                state.fail("render pass command interval is not closed");
            } else if (state.submits != 1L) {
                state.fail("package does not contain exactly one terminal submit");
            } else if (packageValue.worldPackage()
                    && (state.worldBegins != 1L || state.worldEnds != 1L || state.presents <= 0L
                    || state.draws <= 0L || state.view == false || state.environment == false
                    || !state.viewport || state.generations.isEmpty() || state.attachmentCheckpoints < state.passEnds)) {
                state.fail("world package is missing required semantic facts");
            }
            if (state.failure == null) {
                for (PipelineBindingProof binding : state.pipelineBindings) {
                    SemanticShaderInterface shader = state.linkedInterfaces.get(binding.programId());
                    // A pipeline may be a stable cross-frame cache entry with
                    // no SHADER_PREPARE event in this package. In that case
                    // its non-zero captured fingerprint is the baseline ABI
                    // witness. When a prepare event is present, however, the
                    // binding must match that linked interface exactly.
                    if (shader != null && shader.fingerprint() != binding.fingerprint()
                            || shader == null && state.pipelinePrograms.containsKey(binding.pipelineId())) {
                        state.fail("pipeline binding does not match linked shader interface:" + binding.pipelineId());
                        break;
                    }
                }
            }
            if (state.sourceWitness != null && (state.sourceWitness.digest() != sourceDigest[0]
                    || state.sourceWitness.eventCount() != state.events - 2L)) {
                state.fail("source witness does not match package event stream"
                        + ":actualEvents=" + state.sourceWitness.eventCount()
                        + ":expectedEvents=" + Math.max(0L, state.events - 2L)
                        + ":actualDigest=" + Long.toUnsignedString(state.sourceWitness.digest(), 16)
                        + ":expectedDigest=" + Long.toUnsignedString(sourceDigest[0], 16)
                        + ":replayedRecorderDigest="
                        + Long.toUnsignedString(replayedSource.snapshot().digest(), 16));
            }
        }
        return state.failure == null
                ? new Result(true, state.events, state.draws, state.generations.size(),
                state.attachmentCheckpoints, digest[0], null)
                : new Result(false, state.events, state.draws, state.generations.size(),
                state.attachmentCheckpoints, digest[0], state.failure);
    }

    private static boolean rangeGenerationKnownOrConsistent(State state, SemanticBufferRange range) {
        if (state == null || range == null || range.bufferId() <= 0L || range.generation() <= 0L
                || state.closedResources.contains(range.bufferId())) return false;
        Long generation = state.resourceGenerations.get(range.bufferId());
        return generation == null || generation.longValue() == range.generation();
    }

    private static boolean rangeGenerationKnownOrConsistent(State state, long bufferId, long generation) {
        if (state == null || bufferId <= 0L || generation <= 0L || state.closedResources.contains(bufferId)) return false;
        Long actual = state.resourceGenerations.get(bufferId);
        return actual == null || actual.longValue() == generation;
    }

    private static VertexBindingState vertexBindingState(State state, long bufferId, long offset,
            long length, long generation, long packedFacts, Object legacy) {
        // Production bindings carry primitive declaration slots in the event
        // itself.  Prefer those slots over the binding-time ownership
        // snapshot: CFR permits a buffer copy/write after a vertex bind and
        // before the draw, so the draw must see the ordered ownership union
        // that exists at its actual replay point.  The immutable snapshot is
        // retained only for legacy host fixtures that do not provide the
        // primitive declaration.
        if (bufferId <= 0L && legacy instanceof SemanticVertexBinding binding) {
            SemanticBufferRange range = binding.declaredRange();
            return new VertexBindingState(range.bufferId(), range.offset(), range.length(), range.generation(),
                    binding.stride(), binding.stepRate(), binding.uvOffset(), binding.uvFormatOrdinal(),
                    binding.complete());
        }
        if (bufferId <= 0L || offset < 0L || length < 0L || generation < 0L || packedFacts < 0L) return null;
        int stride = (int)(packedFacts & 0xffffL);
        int stepRate = (int)((packedFacts >>> 16) & 0xffffL);
        int uvOffset = (int)((packedFacts >>> 32) & 0xffffL) - 1;
        int uvFormat = (int)((packedFacts >>> 48) & 0xffffL) - 1;
        // A vertex binding is an envelope; CFR may bind a large persistent
        // backing buffer while a draw consumes only a small subrange. Require
        // at least one owned witness here and prove the exact byte interval at
        // each draw below. Requiring the whole envelope would reject valid
        // static/ring-buffer bindings and does not improve safety.
        // Ownership is intentionally checked lazily in complete(state) and
        // covers(state,...), rather than frozen at VERTEX_BIND.  This keeps
        // declaration capture cheap and preserves writes/copies ordered
        // between bind and draw without requiring a second data snapshot.
        boolean complete = length > 0L && generation > 0L && stride > 0;
        return new VertexBindingState(bufferId, offset, length, generation, stride, stepRate,
                uvOffset, uvFormat, complete);
    }

    private static void rememberOwnedRange(State state, SemanticOwnedRange range) {
        if (state == null || range == null || !range.complete()) return;
        state.ownedBufferRanges.computeIfAbsent(range.range().bufferId(), ignored -> new ArrayList<>()).add(range);
    }

    private static boolean ownsRange(State state, SemanticBufferRange requested) {
        if (state == null || requested == null) return false;
        return ownsRange(state, requested.bufferId(), requested.offset(), requested.length(), requested.generation());
    }

    private static boolean ownsRange(State state, long bufferId, long offset, long length, long generation) {
        if (state == null || bufferId <= 0L || offset < 0L || length < 0L || generation <= 0L) return false;
        ArrayList<SemanticOwnedRange> ranges = state.ownedBufferRanges.get(bufferId);
        if (ranges == null) return false;
        if (length == 0L) return true;
        final long end;
        try {
            end = Math.addExact(offset, length);
        } catch (ArithmeticException overflow) {
            return false;
        }

        // A resource can be populated by several bounded writes.  The worker
        // must prove the exact draw interval against their union, not require
        // one historical write to span the whole interval.  Only equal-
        // generation, readable segments participate; a gap remains a hard
        // failure and cannot be hidden by a larger envelope declaration.
        long cursor = offset;
        while (cursor < end) {
            long next = cursor;
            for (SemanticOwnedRange range : ranges) {
                if (range == null || !range.complete() || range.range().generation() != generation
                        || range.range().offset() > cursor) continue;
                long rangeEnd;
                try {
                    rangeEnd = Math.addExact(range.range().offset(), range.range().length());
                } catch (ArithmeticException overflow) {
                    continue;
                }
                if (rangeEnd > next) next = Math.min(end, rangeEnd);
            }
            if (next <= cursor) return false;
            cursor = next;
        }
        return true;
    }

    private static boolean ownsAnyRange(State state, long bufferId, long offset, long length, long generation) {
        if (state == null || bufferId <= 0L || offset < 0L || length <= 0L || generation <= 0L) return false;
        ArrayList<SemanticOwnedRange> ranges = state.ownedBufferRanges.get(bufferId);
        if (ranges == null) return false;
        long end;
        try {
            end = Math.addExact(offset, length);
        } catch (ArithmeticException overflow) {
            return false;
        }
        for (SemanticOwnedRange range : ranges) {
            if (range.range().generation() == generation && range.complete()) {
                long witnessEnd;
                try { witnessEnd = Math.addExact(range.range().offset(), range.range().length()); }
                catch (ArithmeticException overflow) { continue; }
                if (range.range().offset() < end && offset < witnessEnd) return true;
            }
        }
        return false;
    }

    private static boolean hasAnyWitness(State state, long bufferId, long offset, long length, long generation) {
        if (state == null || bufferId <= 0L || offset < 0L || length <= 0L || generation <= 0L) return false;
        ArrayList<SemanticOwnedRange> ranges = state.ownedBufferRanges.get(bufferId);
        if (ranges == null) return false;
        long end;
        try { end = Math.addExact(offset, length); }
        catch (ArithmeticException overflow) { return false; }
        for (SemanticOwnedRange range : ranges) {
            if (range.range().generation() != generation || !range.complete()) continue;
            long witnessEnd;
            try { witnessEnd = Math.addExact(range.range().offset(), range.range().length()); }
            catch (ArithmeticException overflow) { continue; }
            if (range.range().offset() < end && offset < witnessEnd) return true;
        }
        return false;
    }

    private static String describeOwnedRanges(State state, long bufferId) {
        ArrayList<SemanticOwnedRange> ranges = state == null ? null : state.ownedBufferRanges.get(bufferId);
        if (ranges == null || ranges.isEmpty()) return "<none>";
        StringBuilder result = new StringBuilder();
        int limit = Math.min(4, ranges.size());
        for (int index = 0; index < limit; index++) {
            if (index > 0) result.append(';');
            SemanticBufferRange range = ranges.get(index).range();
            result.append(range.offset()).append('+').append(range.length()).append('@').append(range.generation());
        }
        if (ranges.size() > limit) result.append(";...").append(ranges.size());
        return result.toString();
    }

    private static boolean textureViewGenerationMatches(State state, long viewId, SemanticTextureInput input) {
        TextureViewFact view = state.textureViews.get(viewId);
        if (view == null) return true;
        Long generation = state.resourceGenerations.get(view.textureId());
        return generation == null || generation.longValue() == input.generation();
    }

    private static boolean textureResourceGenerationMatches(State state, long resourceId,
            SemanticTextureInput input) {
        TextureViewFact view = state.textureViews.get(resourceId);
        long canonicalId = view == null ? resourceId : view.textureId();
        Long generation = state.resourceGenerations.get(canonicalId);
        return generation == null || generation.longValue() == input.generation();
    }

    private static boolean resourceGenerationMatches(State state, long resourceId, long generation) {
        TextureViewFact view = state.textureViews.get(resourceId);
        long canonicalId = view == null ? resourceId : view.textureId();
        Long actual = state.resourceGenerations.get(canonicalId);
        return actual == null || actual.longValue() == generation;
    }

    private static boolean validTextureRegion(SemanticTextureDescription description, int mip, int layer,
            int x, int y, int width, int height) {
        if (description == null || mip < 0 || mip >= description.mipLevels() || layer < 0
                || layer >= description.depthOrLayers() || x < 0 || y < 0 || width <= 0 || height <= 0) {
            return false;
        }
        long mipWidth = Math.max(1L, ((long)description.width()) >> Math.min(mip, 62));
        long mipHeight = Math.max(1L, ((long)description.height()) >> Math.min(mip, 62));
        try {
            return Math.addExact(x, width) <= mipWidth && Math.addExact(y, height) <= mipHeight;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean validTextureRegion(SemanticTextureWriteFacts write, int mip, int layer) {
        if (write == null || write.textureWidth() <= 0 || write.textureHeight() <= 0
                || write.depthOrLayers() <= 0 || write.mipLevels() <= 0 || write.blockSize() <= 0
                || mip < 0 || mip >= write.mipLevels() || layer < 0 || layer >= write.depthOrLayers()) {
            return false;
        }
        long mipWidth = Math.max(1L, ((long)write.textureWidth()) >> Math.min(mip, 62));
        long mipHeight = Math.max(1L, ((long)write.textureHeight()) >> Math.min(mip, 62));
        try {
            return Math.addExact(write.x(), write.width()) <= mipWidth
                    && Math.addExact(write.y(), write.height()) <= mipHeight;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean validateTextureCopyBounds(State state, SemanticTextureCopyFacts copy) {
        if (!resourceGenerationMatches(state, copy.sourceResourceId(), copy.sourceGeneration())
                || !resourceGenerationMatches(state, copy.destinationResourceId(), copy.destinationGeneration())) {
            return false;
        }
        SemanticTextureDescription source = state.textureDescriptions.get(copy.sourceResourceId());
        if (source == null) source = copy.sourceDescription();
        SemanticTextureDescription destination = state.textureDescriptions.get(copy.destinationResourceId());
        if (destination == null) destination = copy.destinationDescription();
        if (copy.direction() == SemanticTextureCopyFacts.Direction.BUFFER_TO_TEXTURE) {
            return destination == null || validTextureRegion(destination, copy.destinationMip(), copy.destinationLayer(),
                    copy.destinationX(), copy.destinationY(), copy.width(), copy.height());
        }
        if (source == null || !validTextureRegion(source, copy.sourceMip(), copy.sourceLayer(), copy.sourceX(),
                copy.sourceY(), copy.width(), copy.height())) return false;
        return copy.direction() != SemanticTextureCopyFacts.Direction.TEXTURE_TO_TEXTURE
                || destination == null || validTextureRegion(destination, copy.destinationMip(), copy.destinationLayer(),
                copy.destinationX(), copy.destinationY(), copy.width(), copy.height());
    }

    private record TextureViewFact(long textureId, long baseMip, long mipLevels) {
    }

    private record PipelineBindingProof(long pipelineId, long programId, long fingerprint) {
    }

    private static long refDigest(Object ref) {
        if (ref == null) return 0L;
        if (ref instanceof String value) return value.hashCode();
        if (ref instanceof SemanticBufferRange range) return range.stableHash();
        if (ref instanceof SemanticCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticTextureCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticTextureWriteFacts write) return write.stableHash();
        if (ref instanceof SemanticScissorFacts scissor) return scissor.stableHash();
        if (ref instanceof SemanticPipelineFacts pipeline) return pipeline.stableHash();
        if (ref instanceof SemanticPipelineBindingFacts binding) return binding.stableHash();
        if (ref instanceof SemanticColorTarget color) return color.stableHash();
        if (ref instanceof SemanticShaderInterface shader) return shader.stableHash();
        if (ref instanceof SemanticViewState view) return view.stableHash();
        if (ref instanceof SemanticEnvironmentState environment) return environment.stableHash();
        if (ref instanceof SemanticOwnedRange range) return range.stableHash();
        if (ref instanceof SemanticOwnedRangeSet set) return set.stableHash();
        if (ref instanceof SemanticOwnershipBinding binding) return binding.stableHash();
        if (ref instanceof SemanticDeferredUniform deferred) return deferred.stableHash();
        if (ref instanceof SemanticVertexBinding binding) return binding.stableHash();
        if (ref instanceof SemanticTextureInput texture) return texture.stableHash();
        if (ref instanceof SemanticTextureDescription texture) return texture.stableHash();
        if (ref instanceof SemanticRenderPassFacts pass) return pass.stableHash();
        if (ref instanceof SemanticAttachmentFacts attachment) return attachment.stableHash();
        if (ref instanceof SemanticSourceWitness witness) return witness.digest() ^ witness.eventCount();
        if (ref instanceof SemanticMultiDrawPayload multi) return multi.stableHash();
        if (ref instanceof SemanticViewState view) return view.stableHash();
        if (ref instanceof SemanticEnvironmentState environment) return environment.stableHash();
        if (ref instanceof long[] values) {
            long result = values.length;
            for (long value : values) result = mix(result ^ value);
            return result;
        }
        if (ref instanceof NativeReadLease lease) {
            return lease.contentFingerprint() ^ lease.length() ^ lease.kind().ordinal();
        }
        return ref.hashCode();
    }

    /**
     * Proves sparse texture reads from the same immutable vertex ownership
     * snapshot used by the geometry checks.  A partial texture is accepted
     * only when every sampled UV lies inside a captured write rectangle and
     * the sampler cannot fetch neighbouring unknown texels.
     */
    private static boolean validateTextureCoverage(State state, DrawState pass, long baseVertex,
            long firstIndex, long count, long indexType, long instanceCount, long firstInstance) {
        if (pass == null || pass.textureInputs.isEmpty() || count == 0L) return true;
        for (TextureBinding binding : pass.textureInputs.values()) {
            if (pass.activeTextureUniforms != null && !pass.activeTextureUniforms.contains(binding.name())) continue;
            SemanticTextureInput input = binding.input();
            if (input.fullCoverage()) continue;
            String samplerFacts = state.samplerDescriptions.get(binding.samplerId());
            boolean nearest = input.samplerFilter() == 1;
            boolean linear = input.samplerFilter() == 2;
            if (!nearest && !linear) {
                state.fail("partial texture uses non-nearest sampler:texture=" + input.resourceId()
                        + ":sampler=" + binding.samplerId() + ":facts="
                        + samplerFacts + ":filterEncoding=" + input.samplerFilter() + ":textureFacts="
                        + state.textureDescriptions.get(input.resourceId()));
                return false;
            }
            if (input.addressModeU() == 0 || input.addressModeV() == 0) {
                state.fail("partial texture sampler address facts are unavailable:texture=" + input.resourceId());
                return false;
            }
            if (input.width() <= 0 || input.height() <= 0 || input.mipLevels() <= 0) {
                state.fail("partial texture has no allocation facts:texture=" + input.resourceId());
                return false;
            }
            UvBounds bounds = uvBounds(state, pass, baseVertex, firstIndex, count, indexType, instanceCount,
                    firstInstance);
            if (bounds == null) {
                state.fail("partial texture UV footprint is unreadable:texture=" + input.resourceId()
                        + ":count=" + count + ":indexType=" + indexType + ":instanceCount=" + instanceCount
                        + ":firstInstance=" + firstInstance + ":baseVertex=" + baseVertex
                        + ":firstIndex=" + firstIndex + ":requiredVertexMask="
                        + Long.toUnsignedString(pass.requiredVertexMask) + ":boundVertexMask="
                        + Long.toUnsignedString(pass.boundVertexMask) + ":vertexBindings="
                        + pass.vertexBindings.keySet() + ":indexRange=" + indexRangeDescription(pass.indexRange)
                        + ":vertexProof=" + vertexBindingsDescription(state, pass, baseVertex, count, instanceCount,
                        firstInstance) + ":probe=" + uvProbe(state, pass, baseVertex, firstIndex, count, indexType, input)
                        + ":coverage=" + textureCoverageDescription(input));
                return false;
            }
            int filterPadding = linear ? 1 : 0;
            if (!coverageContainsUvVertices(state, input, pass, baseVertex, firstIndex, count, indexType,
                    instanceCount, firstInstance, filterPadding)) {
                state.fail("partial texture UV footprint is outside owned content:texture=" + input.resourceId()
                        + ":uv=" + bounds + ":gap=" + textureCoverageGap(state, input, pass, baseVertex,
                        firstIndex, count, indexType, instanceCount, firstInstance, filterPadding)
                        + ":coverage=" + textureCoverageDescription(input));
                return false;
            }
        }
        return true;
    }

    /**
     * Failure-only witness for sparse texture validation. It mirrors the
     * production UV walk but stops at the first uncovered sample, exposing
     * the exact vertex and texel that caused rejection. This method is never
     * called on a successful draw and therefore cannot affect the hot path.
     */
    private static String textureCoverageGap(State state, SemanticTextureInput input, DrawState pass,
            long baseVertex, long firstIndex, long count, long indexType, long instanceCount,
            long firstInstance, int padding) {
        VertexBindingState uvBinding = null;
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            VertexBindingState candidate = pass.vertexBindings.get((long) Long.numberOfTrailingZeros(bit));
            if (candidate != null && candidate.uvOffset >= 0 && candidate.uvFormat == 1) {
                uvBinding = candidate;
                break;
            }
        }
        if (uvBinding == null) return "no-uv-binding";
        int indexBytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        long limit = Math.min(count, MAX_UV_VERTICES);
        for (long i = 0L; i < limit; i++) {
            try {
                long element = indexType >= 0L
                        ? readUnsignedIndex(pass.indexRange,
                        Math.addExact(Math.multiplyExact(firstIndex, indexBytes),
                                Math.multiplyExact(i, indexBytes)), indexBytes)
                        : i;
                long vertex = Math.addExact(baseVertex, element);
                long offset = Math.addExact(uvBinding.offset,
                        Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
                float u = readBindingFloat(state, uvBinding, offset);
                float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
                if (!Float.isFinite(u) || !Float.isFinite(v)) {
                    return "sample=" + i + ":vertex=" + vertex + ":offset=" + offset + ":unreadable";
                }
                int centerX = addressTexel((long) Math.floor(u * input.width()), input.width(), input.addressModeU());
                int centerY = addressTexel((long) Math.floor(v * input.height()), input.height(), input.addressModeV());
                if (centerX < 0 || centerY < 0) {
                    return "sample=" + i + ":vertex=" + vertex + ":uv=" + u + "," + v + ":address=unknown";
                }
                for (int dy = -padding; dy <= padding; dy++) {
                    for (int dx = -padding; dx <= padding; dx++) {
                        int sampleX = centerX + dx;
                        int sampleY = centerY + dy;
                        int addressedX = sampleX;
                        int addressedY = sampleY;
                        if (addressedX < 0 || addressedX >= input.width()) {
                            if (input.addressModeU() == 1) addressedX = Math.floorMod(addressedX, input.width());
                            else if (input.addressModeU() == 2) addressedX = Math.max(0,
                                    Math.min(input.width() - 1, addressedX));
                            else return "sample=" + i + ":vertex=" + vertex + ":uv=" + u + "," + v
                                    + ":texel=" + sampleX + "," + sampleY + ":addressU=unknown";
                        }
                        if (addressedY < 0 || addressedY >= input.height()) {
                            if (input.addressModeV() == 1) addressedY = Math.floorMod(addressedY, input.height());
                            else if (input.addressModeV() == 2) addressedY = Math.max(0,
                                    Math.min(input.height() - 1, addressedY));
                            else return "sample=" + i + ":vertex=" + vertex + ":uv=" + u + "," + v
                                    + ":texel=" + sampleX + "," + sampleY + ":addressV=unknown";
                        }
                        if (!isTextureTexelCovered(input, addressedX, addressedY)) {
                            return "sample=" + i + ":vertex=" + vertex + ":offset=" + offset + ":uv=" + u + "," + v
                                    + ":center=" + centerX + "," + centerY + ":texel=" + sampleX + "," + sampleY
                                    + ":addressed=" + addressedX + "," + addressedY;
                        }
                    }
                }
            } catch (RuntimeException failure) {
                return "sample=" + i + ":error=" + failure.getClass().getSimpleName();
            }
        }
        return "no-specific-gap";
    }

    /** Small failure-only probe used to distinguish unreadable bytes from an
     * out-of-rectangle UV without rescanning the draw in the hot path. */
    private static String uvProbe(State state, DrawState pass, long baseVertex, long firstIndex, long count,
            long indexType, SemanticTextureInput input) {
        VertexBindingState uvBinding = null;
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            VertexBindingState candidate = pass.vertexBindings.get((long)Long.numberOfTrailingZeros(bit));
            if (candidate != null && candidate.uvOffset >= 0 && candidate.uvFormat == 1) {
                uvBinding = candidate;
                break;
            }
        }
        if (uvBinding == null) return "no-uv-binding";
        StringBuilder result = new StringBuilder();
        int indexBytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        int samples = (int)Math.min(4L, Math.max(0L, count));
        for (int i = 0; i < samples; i++) {
            if (i > 0) result.append(';');
            try {
                long element = indexType >= 0L
                        ? readUnsignedIndex(pass.indexRange,
                        Math.addExact(Math.multiplyExact(firstIndex, indexBytes),
                                Math.multiplyExact((long)i, indexBytes)), indexBytes)
                        : i;
                long vertex = Math.addExact(baseVertex, element);
                long offset = Math.addExact(uvBinding.offset,
                        Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
                float u = readBindingFloat(state, uvBinding, offset);
                float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
                if (!Float.isFinite(u) || !Float.isFinite(v)) {
                    result.append("i=").append(i).append("/v=").append(vertex).append("/unreadable@")
                            .append(offset);
                    continue;
                }
                result.append("i=").append(i).append("/v=").append(vertex).append("/uv=")
                        .append(u).append(',').append(v).append("/covered=")
                        .append(texturePointCovered(input, u, v, 0));
            } catch (RuntimeException failure) {
                result.append("i=").append(i).append("/error=").append(failure.getClass().getSimpleName());
            }
        }
        return result.toString();
    }

    /**
     * Atlas draws commonly batch many disjoint glyph quads.  A single min/max
     * UV rectangle would bridge the untouched gaps between those quads and
     * reject valid content.  Validate every actually-read vertex sample (and
     * its linear-filter neighbourhood) against the captured write rectangles.
     */
    private static boolean coverageContainsUvVertices(State state, SemanticTextureInput input, DrawState pass,
            long baseVertex, long firstIndex, long count, long indexType, long instanceCount,
            long firstInstance, int padding) {
        VertexBindingState uvBinding = null;
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            VertexBindingState candidate = pass.vertexBindings.get((long) Long.numberOfTrailingZeros(bit));
            if (candidate != null && candidate.uvOffset >= 0 && candidate.uvFormat == 1) {
                uvBinding = candidate;
                break;
            }
        }
        if (uvBinding == null || uvBinding.stride <= 0 || count < 0L || count > MAX_UV_VERTICES
                || instanceCount < 0L || firstInstance < 0L) return false;
        if (indexType >= 0L) {
            int indexBytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
            if (indexBytes == 0 || firstIndex < 0L) return false;
            for (long index = 0L; index < count; index++) {
                long elementOffset = Math.addExact(Math.multiplyExact(firstIndex, indexBytes),
                        Math.multiplyExact(index, indexBytes));
                long element = readUnsignedIndex(pass.indexRange, elementOffset, indexBytes);
                long vertex = Math.addExact(baseVertex, element);
                long offset = Math.addExact(uvBinding.offset,
                        Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
                float u = readBindingFloat(state, uvBinding, offset);
                float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
                if (!Float.isFinite(u) || !Float.isFinite(v)
                        || !texturePointCovered(input, u, v, padding)) return false;
            }
            return true;
        }
        if (baseVertex < 0L) return false;
        long lastVertex = Math.addExact(baseVertex, Math.max(0L, count - 1L));
        if (lastVertex < baseVertex || lastVertex - baseVertex >= MAX_UV_VERTICES) return false;
        long firstVertex = baseVertex;
        for (long vertex = firstVertex; vertex <= lastVertex; vertex++) {
            long offset = Math.addExact(uvBinding.offset,
                    Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
            float u = readBindingFloat(state, uvBinding, offset);
            float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
            if (!Float.isFinite(u) || !Float.isFinite(v)
                    || !texturePointCovered(input, u, v, padding)) return false;
            if (vertex == Long.MAX_VALUE) break;
        }
        return true;
    }

    private static boolean texturePointCovered(SemanticTextureInput input, float u, float v, int padding) {
        if (input == null || input.width() <= 0 || input.height() <= 0
                || u < 0.0f || u > 1.0f || v < 0.0f || v > 1.0f) return false;
        int centerX = addressTexel((long) Math.floor(u * input.width()), input.width(), input.addressModeU());
        int centerY = addressTexel((long) Math.floor(v * input.height()), input.height(), input.addressModeV());
        if (centerX < 0 || centerY < 0) return false;
        for (int dy = -padding; dy <= padding; dy++) {
            for (int dx = -padding; dx <= padding; dx++) {
                int sampleX = centerX + dx;
                int sampleY = centerY + dy;
                if (sampleX < 0 || sampleX >= input.width()) {
                    if (input.addressModeU() == 1) sampleX = Math.floorMod(sampleX, input.width());
                    else if (input.addressModeU() == 2) sampleX = Math.max(0,
                            Math.min(input.width() - 1, sampleX));
                    else return false;
                }
                if (sampleY < 0 || sampleY >= input.height()) {
                    if (input.addressModeV() == 1) sampleY = Math.floorMod(sampleY, input.height());
                    else if (input.addressModeV() == 2) sampleY = Math.max(0,
                            Math.min(input.height() - 1, sampleY));
                    else return false;
                }
                if (!isTextureTexelCovered(input, sampleX, sampleY)) return false;
            }
        }
        return true;
    }

    private static int addressTexel(long coordinate, int extent, int addressMode) {
        if (extent <= 0 || coordinate < Integer.MIN_VALUE || coordinate > Integer.MAX_VALUE) return -1;
        int value = (int) coordinate;
        if (addressMode == 1) return Math.floorMod(value, extent); // REPEAT
        if (addressMode == 2) return Math.max(0, Math.min(extent - 1, value)); // CLAMP_TO_EDGE
        return value >= 0 && value < extent ? value : -1;
    }

    /** True when any owned write rectangle contains one texel of the sample footprint. */
    private static boolean isTextureTexelCovered(SemanticTextureInput input, int x, int y) {
        for (SemanticTextureCoverage coverage : input.coverageView()) {
            if (coverage == null || coverage.mip() != 0 || coverage.layer() != 0) continue;
            long right = (long) coverage.x() + coverage.width();
            long bottom = (long) coverage.y() + coverage.height();
            if (x >= coverage.x() && x < right && y >= coverage.y() && y < bottom) return true;
        }
        return false;
    }

    private static boolean validateMultiTextureCoverage(State state, DrawState pass,
            SemanticMultiDrawPayload multi, boolean indexed) {
        if (pass == null || pass.textureInputs.isEmpty()) return true;
        int[] counts = multi.counts();
        int[] vertices = multi.vertexOffsets();
        long[] first = multi.firstIndexOffsets();
        for (int index = 0; index < counts.length; index++) {
            if (!validateTextureCoverage(state, pass, vertices[index], indexed ? first[index] : 0L,
                    counts[index], indexed ? 0L : -1L, 1L, 0L)) return false;
        }
        return true;
    }

    private static boolean validateIndirectTextureCoverage(State state, DrawState pass,
            long[] decoded, int drawCount, boolean indexed) {
        if (pass == null || pass.textureInputs.isEmpty()) return true;
        int stride = indexed ? 5 : 4;
        for (int index = 0; index < drawCount; index++) {
            int base = index * stride;
            long count = decoded[base];
            long instances = decoded[base + 1];
            long first = decoded[base + 2];
            long vertex = indexed ? decoded[base + 3] : first;
            long firstInstance = indexed ? decoded[base + 4] : decoded[base + 3];
            if (!validateTextureCoverage(state, pass, vertex, indexed ? first : 0L, count,
                    indexed ? 0L : -1L, instances, firstInstance)) return false;
        }
        return true;
    }

    private static UvBounds uvBounds(State state, DrawState pass, long baseVertex, long firstIndex, long count,
            long indexType, long instanceCount, long firstInstance) {
        VertexBindingState uvBinding = null;
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            VertexBindingState candidate = pass.vertexBindings.get((long)Long.numberOfTrailingZeros(bit));
            if (candidate != null && candidate.uvOffset >= 0 && candidate.uvFormat == 1) {
                uvBinding = candidate;
                break;
            }
        }
        if (uvBinding == null || uvBinding.stride <= 0 || count < 0L || count > MAX_UV_VERTICES
                || instanceCount < 0L || firstInstance < 0L) return null;
        UvBounds result = new UvBounds(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY);
        if (indexType >= 0L) {
            int indexBytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
            if (indexBytes == 0 || firstIndex < 0L) return null;
            for (long index = 0L; index < count; index++) {
                long elementOffset;
                try {
                    elementOffset = Math.addExact(Math.multiplyExact(firstIndex, indexBytes),
                            Math.multiplyExact(index, indexBytes));
                } catch (ArithmeticException failure) {
                    return null;
                }
                long element;
                try {
                    element = readUnsignedIndex(pass.indexRange, elementOffset, indexBytes);
                    long vertex = Math.addExact(baseVertex, element);
                    long offset = Math.addExact(uvBinding.offset,
                            Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
                    float u = readBindingFloat(state, uvBinding, offset);
                    float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
                    if (!Float.isFinite(u) || !Float.isFinite(v)) return null;
                    result = result.include(u, v);
                } catch (ArithmeticException | IndexOutOfBoundsException failure) {
                    return null;
                }
            }
            return result;
        }
        if (baseVertex < 0L) return null;
        long lastVertex;
        try {
            lastVertex = Math.addExact(baseVertex, Math.max(0L, count - 1L));
        } catch (ArithmeticException failure) {
            return null;
        }
        if (lastVertex < baseVertex || lastVertex - baseVertex >= MAX_UV_VERTICES) return null;
        for (long vertex = baseVertex; vertex <= lastVertex; vertex++) {
            long offset;
            try {
                offset = Math.addExact(uvBinding.offset,
                        Math.addExact(Math.multiplyExact(vertex, uvBinding.stride), uvBinding.uvOffset));
            } catch (ArithmeticException failure) {
                return null;
            }
            float u = readBindingFloat(state, uvBinding, offset);
            float v = readBindingFloat(state, uvBinding, Math.addExact(offset, 4L));
            if (!Float.isFinite(u) || !Float.isFinite(v)) return null;
            result = result.include(u, v);
            if (vertex == Long.MAX_VALUE) break;
        }
        return result;
    }

    private static float readBindingFloat(State state, VertexBindingState binding, long offset) {
        ArrayList<SemanticOwnedRange> ranges = state.ownedBufferRanges.get(binding.bufferId);
        if (ranges == null) return Float.NaN;
        for (SemanticOwnedRange segment : ranges) {
            if (segment != null && segment.covers(offset, 4)) {
                try {
                    return segment.lease().readFloatAt(Math.toIntExact(offset - segment.range().offset()));
                } catch (RuntimeException failure) {
                    return Float.NaN;
                }
            }
        }
        return Float.NaN;
    }

    private static long readUnsignedIndex(Object range, long offset, int bytes) {
        if (range instanceof SemanticOwnedRange owned) {
            if (owned.covers(offset, bytes)) {
                return readUnsignedAt(owned.lease(), offset - owned.range().offset(), bytes);
            }
        } else if (range instanceof SemanticOwnershipBinding binding) {
            for (SemanticOwnedRange segment : binding.snapshot().segmentsView()) {
                if (segment.covers(offset, bytes)) {
                    return readUnsignedAt(segment.lease(), offset - segment.range().offset(), bytes);
                }
            }
        } else if (range instanceof SemanticOwnedRangeSet set) {
            for (SemanticOwnedRange segment : set.segmentsView()) {
                if (segment.covers(offset, bytes)) {
                    return readUnsignedAt(segment.lease(), offset - segment.range().offset(), bytes);
                }
            }
        }
        throw new ArithmeticException("index bytes are not owned");
    }

    private static long readUnsignedAt(NativeReadLease lease, long offset, int bytes) {
        int index = Math.toIntExact(offset);
        return bytes == 2 ? lease.readUnsignedShortAt(index) : Integer.toUnsignedLong(lease.readIntAt(index));
    }

    private static boolean coverageContains(SemanticTextureInput input,
            int textureWidth, int textureHeight, UvBounds bounds, int padding) {
        if (bounds.isEmpty()) return true;
        if (bounds.minU() < 0.0f || bounds.maxU() > 1.0f || bounds.minV() < 0.0f || bounds.maxV() > 1.0f) {
            return false;
        }
        int x = (int)Math.floor(bounds.minU() * textureWidth) - padding;
        int y = (int)Math.floor(bounds.minV() * textureHeight) - padding;
        int right = (int)Math.ceil(bounds.maxU() * textureWidth) + padding;
        int bottom = (int)Math.ceil(bounds.maxV() * textureHeight) + padding;
        x = Math.max(0, Math.min(textureWidth, x));
        y = Math.max(0, Math.min(textureHeight, y));
        right = Math.max(x, Math.min(textureWidth, right));
        bottom = Math.max(y, Math.min(textureHeight, bottom));
        if (right <= x || bottom <= y) return true;
        ArrayList<SemanticTextureCoverage> rectangles = new ArrayList<>();
        ArrayList<Integer> xs = new ArrayList<>();
        ArrayList<Integer> ys = new ArrayList<>();
        xs.add(x); xs.add(right); ys.add(y); ys.add(bottom);
        for (SemanticTextureCoverage coverage : input.coverageView()) {
            if (coverage == null || coverage.mip() != 0 || coverage.layer() != 0) continue;
            int left = Math.max(x, coverage.x());
            int top = Math.max(y, coverage.y());
            int coveredRight = Math.min(right, coverage.x() + coverage.width());
            int coveredBottom = Math.min(bottom, coverage.y() + coverage.height());
            if (left >= coveredRight || top >= coveredBottom) continue;
            rectangles.add(new SemanticTextureCoverage(0, 0, left, top,
                    coveredRight - left, coveredBottom - top));
            xs.add(left); xs.add(coveredRight); ys.add(top); ys.add(coveredBottom);
        }
        if (rectangles.isEmpty()) return false;
        int[] xValues = uniqueSorted(xs);
        int[] yValues = uniqueSorted(ys);
        for (int yi = 0; yi + 1 < yValues.length; yi++) {
            for (int xi = 0; xi + 1 < xValues.length; xi++) {
                boolean covered = false;
                for (SemanticTextureCoverage rectangle : rectangles) {
                    if (rectangle.x() <= xValues[xi] && rectangle.x() + rectangle.width() >= xValues[xi + 1]
                            && rectangle.y() <= yValues[yi] && rectangle.y() + rectangle.height() >= yValues[yi + 1]) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) return false;
            }
        }
        return true;
    }

    private static int[] uniqueSorted(ArrayList<Integer> values) {
        int[] result = new int[values.size()];
        for (int index = 0; index < values.size(); index++) result[index] = values.get(index);
        java.util.Arrays.sort(result);
        int count = 0;
        for (int value : result) if (count == 0 || result[count - 1] != value) result[count++] = value;
        return java.util.Arrays.copyOf(result, count);
    }

    private static String textureCoverageDescription(SemanticTextureInput input) {
        StringBuilder result = new StringBuilder();
        SemanticTextureCoverage[] coverage = input.coverageView();
        // The source texture segment table is bounded, so a complete failure
        // witness can include every rectangle without creating unbounded
        // diagnostic history. This keeps atlas failures self-contained.
        for (int index = 0; index < coverage.length && index < 256; index++) {
            if (index > 0) result.append(';');
            SemanticTextureCoverage value = coverage[index];
            result.append(value.mip()).append('/').append(value.layer()).append('@')
                    .append(value.x()).append(',').append(value.y()).append('+')
                    .append(value.width()).append('x').append(value.height());
        }
        if (coverage.length > 256) result.append(";...");
        return result.toString();
    }

    private record UvBounds(float minU, float maxU, float minV, float maxV) {
        private UvBounds include(float u, float v) {
            return new UvBounds(Math.min(minU, u), Math.max(maxU, u), Math.min(minV, v), Math.max(maxV, v));
        }

        private boolean isEmpty() {
            return minU == Float.POSITIVE_INFINITY;
        }

        private static UvBounds emptyBounds() {
            return new UvBounds(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY);
        }
    }

    private static boolean validateIndexCoverage(Object range, long indexType, long firstIndex,
            long count) {
        int bytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        try {
            return bytes > 0 && firstIndex >= 0L && count >= 0L && range != null
                    && indexRangeCovers(range, Math.multiplyExact(firstIndex, bytes),
                    Math.multiplyExact(count, bytes));
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static String indexRangeDescription(Object range) {
        if (range instanceof SemanticOwnedRange owned) {
            return owned.range().bufferId() + "@" + owned.range().offset() + "+" + owned.range().length()
                    + ":complete=" + owned.complete();
        }
        if (range instanceof SemanticOwnedRangeSet set) {
            StringBuilder result = new StringBuilder()
                    .append(set.declaredRange().bufferId()).append('@')
                    .append(set.declaredRange().offset()).append('+')
                    .append(set.declaredRange().length()).append(":segments=");
            SemanticOwnedRange[] segments = set.segmentsView();
            for (int index = 0; index < segments.length && index < 6; index++) {
                if (index > 0) result.append(';');
                SemanticBufferRange rangeValue = segments[index].range();
                result.append(rangeValue.offset()).append('+').append(rangeValue.length())
                        .append('/').append(segments[index].complete());
            }
            if (segments.length > 6) result.append(";...");
            return result.toString();
        }
        if (range instanceof SemanticOwnershipBinding binding) {
            StringBuilder result = new StringBuilder()
                    .append(binding.declaredRange().bufferId()).append('@')
                    .append(binding.declaredRange().offset()).append('+')
                    .append(binding.declaredRange().length()).append(":segments=");
            SemanticOwnedRange[] segments = binding.snapshot().segmentsView();
            for (int index = 0; index < segments.length && index < 6; index++) {
                if (index > 0) result.append(';');
                SemanticBufferRange rangeValue = segments[index].range();
                result.append(rangeValue.offset()).append('+').append(rangeValue.length())
                        .append('/').append(segments[index].complete());
            }
            if (segments.length > 6) result.append(";...");
            return result.toString();
        }
        return "<none>";
    }

    private static String rangeSetDescription(SemanticOwnedRangeSet set) {
        StringBuilder result = new StringBuilder();
        SemanticOwnedRange[] segments = set.segmentsView();
        for (int index = 0; index < segments.length && index < 6; index++) {
            if (index > 0) result.append(';');
            SemanticBufferRange value = segments[index].range();
            result.append(value.offset()).append('+').append(value.length())
                    .append('@').append(value.generation()).append('/').append(segments[index].complete());
        }
        if (segments.length > 6) result.append(";...");
        return result.toString();
    }

    private static String vertexBindingsDescription(State state, DrawState pass, long baseVertex, long count,
            long instanceCount, long firstInstance) {
        StringBuilder result = new StringBuilder("mask=")
                .append(Long.toUnsignedString(pass.requiredVertexMask));
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            int slot = Long.numberOfTrailingZeros(bit);
            VertexBindingState binding = pass.vertexBindings.get((long)slot);
            result.append(";slot=").append(slot);
            if (binding == null) {
                result.append("<missing>");
                continue;
            }
            long elementStart = binding.stepRate == 0 ? baseVertex
                    : Math.floorDiv(firstInstance, binding.stepRate);
            long elementCount = binding.stepRate == 0 ? count : Math.max(0L,
                    (Math.addExact(firstInstance, instanceCount) + binding.stepRate - 1L)
                            / binding.stepRate - elementStart);
            long offset;
            long length;
            try {
                offset = Math.addExact(binding.offset, Math.multiplyExact(elementStart, binding.stride));
                length = Math.multiplyExact(elementCount, binding.stride);
            } catch (ArithmeticException overflow) {
                result.append(":overflow");
                continue;
            }
            result.append(":range=").append(binding.bufferId).append('@').append(offset).append('+').append(length)
                    .append(":stride=").append(binding.stride).append(":complete=").append(binding.complete(state))
                    .append(":covers=").append(binding.covers(state, offset, length)).append(":witnesses=");
            ArrayList<SemanticOwnedRange> owned = state.ownedBufferRanges.get(binding.bufferId);
            SemanticOwnedRange[] witnesses = owned == null ? new SemanticOwnedRange[0]
                    : owned.toArray(SemanticOwnedRange[]::new);
            for (int index = 0; index < witnesses.length && index < 6; index++) {
                if (index > 0) result.append(';');
                SemanticBufferRange witness = witnesses[index].range();
                result.append(witness.offset()).append('+').append(witness.length())
                        .append('/').append(witnesses[index].complete());
            }
            if (witnesses.length > 6) result.append(";...");
        }
        return result.toString();
    }

    private static boolean indexRangeCovers(Object range, long offset, long length) {
        if (range instanceof SemanticOwnedRange owned) return owned.covers(offset, length);
        if (range instanceof SemanticOwnedRangeSet set) return set.covers(offset, length);
        if (range instanceof SemanticOwnershipBinding binding) return binding.covers(offset, length);
        return false;
    }

    private static SemanticOwnedRange indexSegment(Object range, long offset, long length) {
        if (range instanceof SemanticOwnedRange owned) {
            return owned.covers(offset, length) ? owned : null;
        }
        if (range instanceof SemanticOwnedRangeSet set) {
            for (SemanticOwnedRange segment : set.segmentsView()) {
                if (segment.covers(offset, length)) return segment;
            }
        }
        if (range instanceof SemanticOwnershipBinding binding) {
            for (SemanticOwnedRange segment : binding.snapshot().segmentsView()) {
                if (segment.covers(offset, length)) return segment;
            }
        }
        return null;
    }

    private static boolean multiChildrenValid(SemanticMultiDrawPayload multi, boolean indexed) {
        long[] first = multi.firstIndexOffsets();
        int[] counts = multi.counts();
        int[] vertices = multi.vertexOffsets();
        if (counts.length != vertices.length || indexed && first.length != counts.length) return false;
        for (int index = 0; index < counts.length; index++) {
            if (counts[index] < 0 || indexed && first[index] < 0) return false;
        }
        return true;
    }

    private static boolean validateVertexCoverage(State state, DrawState pass, long baseVertex, long count) {
        return validateVertexCoverage(state, pass, baseVertex, count, 1L, 0L);
    }

    private static boolean validateVertexCoverage(State state, DrawState pass, long baseVertex, long count,
            long instanceCount, long firstInstance) {
        if (count == 0L) return true;
        if (baseVertex < 0L || count < 0L || instanceCount < 0L || firstInstance < 0L) return false;
        for (long bit = pass.requiredVertexMask; bit != 0L; bit &= bit - 1L) {
            int slot = Long.numberOfTrailingZeros(bit);
            VertexBindingState binding = pass.vertexBindings.get((long)slot);
            // A vertex bind is an envelope over a backing slice.  Only the
            // bytes the draw actually indexes must be resident; requiring an
            // ownership witness for the entire envelope rejects valid ring
            // buffers whose untouched tail has never been written.
            if (binding == null || !binding.declarationComplete()) return false;
            try {
                long elementStart;
                long elementCount;
                if (binding.stepRate == 0) {
                    elementStart = baseVertex;
                    elementCount = count;
                } else {
                    elementStart = Math.floorDiv(firstInstance, binding.stepRate);
                    long endInstance = Math.addExact(firstInstance, instanceCount);
                    elementCount = Math.max(0L, (endInstance + binding.stepRate - 1L)
                            / binding.stepRate - elementStart);
                }
                long offset = Math.multiplyExact(elementStart, binding.stride);
                long length = Math.multiplyExact(elementCount, binding.stride);
                if (!binding.covers(state, offset + binding.offset, length)) return false;
            } catch (ArithmeticException overflow) {
                return false;
            }
        }
        return true;
    }

    private static boolean validateIndexedVertexCoverage(State state, DrawState pass, long baseVertex, long indexType,
            long firstIndex, long count, long instanceCount, long firstInstance) {
        if (pass.indexRange == null || !validateIndexCoverage(pass.indexRange, indexType, firstIndex, count)) return false;
        int bytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        if (count < 0L || count > MAX_UV_VERTICES || count > Integer.MAX_VALUE) return false;
        if (count == 0L) return true;
        try {
            for (long index = 0; index < count; index++) {
                long position = Math.addExact(Math.multiplyExact(firstIndex + index, bytes), 0L);
                SemanticOwnedRange segment = indexSegment(pass.indexRange, position, bytes);
                if (segment == null) return false;
                int local = Math.toIntExact(position - segment.range().offset());
                long value = readUnsignedAt(segment.lease(), local, bytes);
                long vertex = Math.addExact(baseVertex, value);
                if (vertex < 0L || !validateVertexCoverage(state, pass, vertex, 1L,
                        instanceCount, firstInstance)) return false;
            }
            return true;
        } catch (RuntimeException overflow) {
            return false;
        }
    }

    /** Failure-only diagnostic; the normal oracle path still performs one bounded index walk. */
    private static String indexedVertexGapDescription(State state, DrawState pass, long baseVertex, long indexType,
            long firstIndex, long count, long instanceCount, long firstInstance) {
        int bytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        if (bytes == 0 || count < 0L || count > MAX_UV_VERTICES || pass == null || pass.indexRange == null) {
            return "invalid-index-descriptor";
        }
        long maxVertex = -1L;
        for (long i = 0L; i < count; i++) {
            try {
                long indexOffset = Math.multiplyExact(Math.addExact(firstIndex, i), bytes);
                SemanticOwnedRange segment = indexSegment(pass.indexRange, indexOffset, bytes);
                if (segment == null) return "index=" + i + ":unowned-index-bytes";
                long value = readUnsignedAt(segment.lease(), indexOffset - segment.range().offset(), bytes);
                long vertex = Math.addExact(baseVertex, value);
                maxVertex = Math.max(maxVertex, vertex);
                if (vertex < 0L || !validateVertexCoverage(state, pass, vertex, 1L, instanceCount, firstInstance)) {
                    return "index=" + i + ":value=" + value + ":vertex=" + vertex
                            + ":maxVertex=" + maxVertex;
                }
            } catch (RuntimeException failure) {
                return "index=" + i + ":error=" + failure.getClass().getSimpleName()
                        + ":maxVertex=" + maxVertex;
            }
        }
        return "unknown:maxVertex=" + maxVertex;
    }

    private static boolean validateMultiIndexedVertexCoverage(State state, DrawState pass, SemanticMultiDrawPayload multi,
            long indexType) {
        long[] first = multi.firstIndexOffsets();
        int[] counts = multi.counts();
        int[] vertices = multi.vertexOffsets();
        for (int index = 0; index < counts.length; index++) {
            if (!validateIndexedVertexCoverage(state, pass, vertices[index], indexType, first[index], counts[index], 1L, 0L)) {
                return false;
            }
        }
        return true;
    }

    private static boolean validateIndirectIndexedVertexCoverage(State state, DrawState pass, long[] decoded, long drawCount,
            long indexType) {
        if (decoded.length != drawCount * 5L) return true;
        for (int index = 0; index < drawCount; index++) {
            int base = index * 5;
            if (!validateIndexedVertexCoverage(state, pass, decoded[base + 3], indexType, decoded[base + 2],
                    decoded[base], decoded[base + 1], decoded[base + 4])) return false;
        }
        return true;
    }

    private static boolean validateMultiVertexCoverage(State state, DrawState pass, SemanticMultiDrawPayload multi) {
        int[] counts = multi.counts();
        int[] vertices = multi.vertexOffsets();
        for (int index = 0; index < counts.length; index++) {
            if (!validateVertexCoverage(state, pass, vertices[index], counts[index])) return false;
        }
        return true;
    }

    private static boolean validateIndirectVertexCoverage(State state, DrawState pass, long[] decoded, long drawCount) {
        boolean indexed = decoded.length == drawCount * 5L;
        int stride = indexed ? 5 : 4;
        if (decoded.length != drawCount * stride) return false;
        for (int index = 0; index < drawCount; index++) {
            long base = index * (long)stride;
            long count = decoded[(int)base];
            long firstVertex = decoded[(int)base + 2];
            if (indexed) firstVertex = decoded[(int)base + 3];
            if (!validateVertexCoverage(state, pass, firstVertex, count)) return false;
        }
        return true;
    }

    private static boolean validateMultiIndexCoverage(Object range, SemanticMultiDrawPayload multi,
            long indexTypeOrdinal) {
        int bytes = indexTypeOrdinal == 0L ? 2 : indexTypeOrdinal == 1L ? 4 : 0;
        if (bytes == 0 || range == null) return false;
        long[] first = multi.firstIndexOffsets();
        int[] counts = multi.counts();
        try {
            for (int index = 0; index < counts.length; index++) {
                if (first[index] < 0L || counts[index] < 0
                        || !indexRangeCovers(range, Math.multiplyExact(first[index], bytes),
                        Math.multiplyExact((long)counts[index], bytes))) return false;
            }
            return true;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean validateIndirectIndexCoverage(Object range, long[] decoded, long drawCount,
            long indexType) {
        if (indexType < 0L) return true;
        if (range == null || decoded.length != drawCount * 5L) return false;
        int bytes = indexType == 0L ? 2 : indexType == 1L ? 4 : 0;
        if (bytes == 0) return false;
        try {
            for (int index = 0; index < drawCount; index++) {
                long base = index * 5L;
                long count = decoded[(int)base];
                long firstIndex = decoded[(int)base + 2];
                if (!indexRangeCovers(range, Math.multiplyExact(firstIndex, bytes),
                        Math.multiplyExact(count, bytes))) return false;
            }
            return true;
        } catch (ArithmeticException | IndexOutOfBoundsException overflow) {
            return false;
        }
    }

    private static long sourceRefDigest(Object ref) {
        if (ref == null) return 0L;
        if (ref instanceof SemanticOwnedRange range) return range.stableHash();
        if (ref instanceof SemanticOwnedRangeSet set) return set.stableHash();
        if (ref instanceof SemanticOwnershipBinding binding) return binding.stableHash();
        if (ref instanceof SemanticDeferredUniform deferred) return deferred.stableHash();
        if (ref instanceof SemanticVertexBinding binding) return binding.stableHash();
        if (ref instanceof SemanticTextureInput texture) return texture.stableHash();
        if (ref instanceof SemanticTextureDescription texture) return texture.stableHash();
        if (ref instanceof SemanticRenderPassFacts pass) return pass.stableHash();
        if (ref instanceof SemanticAttachmentFacts attachment) return attachment.stableHash();
        if (ref instanceof SemanticMultiDrawPayload multi) return multi.stableHash();
        if (ref instanceof SemanticBufferRange range) return range.stableHash();
        if (ref instanceof SemanticCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticTextureCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticScissorFacts scissor) return scissor.stableHash();
        if (ref instanceof SemanticTextureWriteFacts write) return write.stableHash();
        if (ref instanceof SemanticPipelineFacts pipeline) return pipeline.stableHash();
        if (ref instanceof SemanticPipelineBindingFacts binding) return binding.stableHash();
        if (ref instanceof SemanticColorTarget color) return color.stableHash();
        if (ref instanceof SemanticShaderInterface shader) return shader.stableHash();
        if (ref instanceof SemanticViewState view) return view.stableHash();
        if (ref instanceof SemanticEnvironmentState environment) return environment.stableHash();
        if (ref instanceof NativeReadLease lease) return leaseDigest(lease);
        if (ref instanceof long[] values) {
            long value = values.length;
            for (long entry : values) value = mix(value ^ entry);
            return value;
        }
        if (ref instanceof NativeReadLease[] leases) {
            long value = leases.length;
            for (NativeReadLease lease : leases) value = mix(value ^ sourceRefDigest(lease));
            return value;
        }
        return ref.hashCode();
    }

    private static long leaseDigest(NativeReadLease lease) {
        // The backing representation may transition from read-through to an
        // owned copy during package sealing.  Fingerprints must describe the
        // captured lease identity, not that internal storage transition.
        return mix(lease.ownershipId() ^ lease.length());
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    private static final class State {
        private final Map<Long, DrawState> passIds = new HashMap<>();
        private final Map<Long, SemanticPipelineFacts> pipelineFacts = new HashMap<>();
        private final Map<Long, Long> pipelinePrograms = new HashMap<>();
        private final Map<Long, SemanticTextureDescription> textureDescriptions = new HashMap<>();
        private final Map<Long, TextureViewFact> textureViews = new HashMap<>();
        private final Set<Long> linkedPrograms = new HashSet<>();
        private final Map<Long, SemanticShaderInterface> linkedInterfaces = new HashMap<>();
        private final Map<String, SemanticShaderSourceFacts> shaderSources = new HashMap<>();
        private final ArrayList<PipelineBindingProof> pipelineBindings = new ArrayList<>();
        private final Set<Long> generations = new HashSet<>();
        private final Map<Long, Long> resourceGenerations = new HashMap<>();
        private final Set<Long> createdResources = new HashSet<>();
        private final Set<Long> closedResources = new HashSet<>();
        private final Set<Long> initializedResources = new HashSet<>();
        private final Map<Long, ArrayList<SemanticOwnedRange>> ownedBufferRanges = new HashMap<>();
        private final Map<Long, SemanticOwnedRange> pendingInitialBuffers = new HashMap<>();
        private final Map<Long, Boolean> nearestSamplers = new HashMap<>();
        private final Map<Long, String> samplerDescriptions = new HashMap<>();
        private boolean samplerCreationFactsPresent;
        private long events;
        private long draws;
        private long presents;
        private long submits;
        private long submitBoundaries;
        private boolean submitSeen;
        private long passBegins;
        private long passEnds;
        private long attachmentCheckpoints;
        private long worldBegins;
        private long worldEnds;
        private int passDepth;
        private long activePassId;
        private long activeExpectedCheckpointCount;
        private long activeCheckpointCount;
        private final Set<Long> activeAttachmentIds = new HashSet<>();
        private boolean view;
        private boolean environment;
        private boolean viewport;
        private SemanticSourceWitness sourceWitness;
        private String failure;

        private void fail(String reason) {
            if (failure == null) failure = reason;
        }
    }

    private static final class DrawState {
        private boolean pipeline;
        private String topology;
        private long requiredVertexMask;
        private long boundVertexMask;
        private final Map<Long, VertexBindingState> vertexBindings = new HashMap<>();
        private boolean index;
        private Object indexRange;
        private boolean uniform;
        private boolean texture;
        private final Set<Long> uniformResources = new HashSet<>();
        private final Map<String, SemanticDeferredUniform> pendingUniforms = new HashMap<>();
        private final Set<Long> textureResources = new HashSet<>();
        private final Map<Long, TextureBinding> textureInputs = new HashMap<>();
        private final Map<String, Long> textureNames = new HashMap<>();
        private Set<String> activeTextureUniforms;

        private boolean bindingsLive(State state) {
            if (state == null) return false;
            for (VertexBindingState binding : vertexBindings.values()) {
                if (state.closedResources.contains(binding.bufferId)) return false;
            }
            if (indexRange instanceof SemanticOwnedRange owned
                    && state.closedResources.contains(owned.range().bufferId())) return false;
            if (indexRange instanceof SemanticOwnedRangeSet set
                    && state.closedResources.contains(set.declaredRange().bufferId())) return false;
            if (indexRange instanceof SemanticOwnershipBinding binding
                    && state.closedResources.contains(binding.declaredRange().bufferId())) return false;
            for (long resource : uniformResources) if (state.closedResources.contains(resource)) return false;
            for (long resource : textureResources) if (state.closedResources.contains(resource)) return false;
            return true;
        }
    }

    private record TextureBinding(SemanticTextureInput input, long samplerId, String name) {
    }

    /** Primitive vertex declaration retained by the worker replay state. */
    private static final class VertexBindingState {
        private final long bufferId;
        private final long offset;
        private final long length;
        private final long generation;
        private final int stride;
        private final int stepRate;
        private final int uvOffset;
        private final int uvFormat;
        private final boolean capturedComplete;

        private VertexBindingState(long bufferId, long offset, long length, long generation,
                int stride, int stepRate, int uvOffset, int uvFormat, boolean capturedComplete) {
            this.bufferId = bufferId;
            this.offset = offset;
            this.length = length;
            this.generation = generation;
            this.stride = stride;
            this.stepRate = stepRate;
            this.uvOffset = uvOffset;
            this.uvFormat = uvFormat;
            this.capturedComplete = capturedComplete;
        }

        private boolean complete(State state) {
            // The declared vertex slice is an envelope. Its complete proof is
            // the existence of owned content in that envelope; exact draw
            // reads are checked by covers() below. Requiring the whole
            // backing slice here rejects valid sparse/ring-buffer bindings.
            long currentGeneration = effectiveGeneration(state);
            return capturedComplete && currentGeneration > 0L
                    && hasAnyWitness(state, bufferId, offset, length, currentGeneration);
        }

        /** Binding-time validation intentionally excludes ownership. */
        private boolean declarationComplete() {
            return capturedComplete;
        }

        private boolean covers(State state, long absoluteOffset, long requestedLength) {
            if (absoluteOffset < offset || requestedLength < 0L) return false;
            try {
                return Math.addExact(absoluteOffset, requestedLength) <= Math.addExact(offset, length)
                        && ownsRange(state, bufferId, absoluteOffset, requestedLength, effectiveGeneration(state));
            } catch (ArithmeticException overflow) {
                return false;
            }
        }

        /**
         * Vertex declarations are persistent API state.  A later ordered
         * write to the same backing buffer changes the resource generation,
         * and subsequent draws read that new generation without rebinding the
         * vertex slot.  Resolve it at draw time while retaining the captured
         * generation as the initial consistency witness.
         */
        private long effectiveGeneration(State state) {
            if (state == null) return generation;
            Long current = state.resourceGenerations.get(bufferId);
            return current == null || current <= 0L ? generation : current;
        }

        private static VertexBindingState from(SemanticVertexBinding binding) {
            SemanticBufferRange range = binding.declaredRange();
            return new VertexBindingState(range.bufferId(), range.offset(), range.length(), range.generation(),
                    binding.stride(), binding.stepRate(), binding.uvOffset(), binding.uvFormatOrdinal(),
                    binding.complete());
        }
    }

    public record Result(boolean valid, long eventCount, long drawCount,
            long generationCount, long attachmentCheckpoints, long parameterDigest,
            String failure) {
        private static Result failure(String reason) {
            return new Result(false, 0L, 0L, 0L, 0L, 0L, reason);
        }
    }
}
