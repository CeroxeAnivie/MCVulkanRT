package top.ceroxe.mcvulkanrt.capture;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public final class MixinTargetBytecodeSelfTest {
    private static final String ENCODER = "com/mojang/blaze3d/opengl/GlCommandEncoder";

    private MixinTargetBytecodeSelfTest() {
    }

    public static void main(String[] args) throws IOException {
        int verified = 0;
        verified += verifyCommandEncoder();
        verified += verifyEncoder();
        verified += verifyDevice();
        verified += verifyRenderPass();
        verified += verifyTransientMemory();
        verified += verifyMappedView();
        verified += verifyFrameFactTargets();
        System.out.println("MIXIN_TARGET_BYTECODE_OK methods=" + verified);
    }

    private static int verifyCommandEncoder() throws IOException {
        ClassShape shape = read("com/mojang/blaze3d/systems/CommandEncoder");
        String nativeImage = "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;)V";
        String nativeImageRegion = "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V";
        String byteBuffer = "(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V";
        requireMethods(shape, new String[][]{
                {"writeToTexture", nativeImage},
                {"writeToTexture", nativeImageRegion},
                {"writeToTexture", byteBuffer}
        });
        requireInvocation(shape, "writeToTexture", nativeImage,
                "com/mojang/blaze3d/systems/CommandEncoder.writeToTexture"
                        + "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V");
        requireInvocation(shape, "writeToTexture", nativeImageRegion,
                "com/mojang/blaze3d/systems/CommandEncoder.writeToTexture"
                        + "(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V");
        return 3;
    }

    private static int verifyEncoder() throws IOException {
        ClassShape shape = read(ENCODER);
        String[][] methods = {
                {"submit", "()V"},
                {"awaitSubmit", "(JJ)Z"},
                {"createRenderPass", "(Lcom/mojang/blaze3d/systems/RenderPassDescriptor;)Lcom/mojang/blaze3d/systems/RenderPassBackend;"},
                {"clearColorTexture", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;)V"},
                {"clearColorAndDepthTextures", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;D)V"},
                {"clearColorAndDepthTextures", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;DIIII)V"},
                {"clearDepthTexture", "(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"},
                {"writeToBuffer", "(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Ljava/nio/ByteBuffer;)V"},
                {"copyToBuffer", "(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"},
                {"writeToTexture", "(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V"},
                {"copyBufferToTexture", "(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;IIIILcom/mojang/blaze3d/textures/GpuTexture;IIIIII)V"},
                {"copyTextureToBuffer", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V"},
                {"copyTextureToTexture", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/textures/GpuTexture;IIIIIII)V"},
                {"presentTexture", "(Lcom/mojang/blaze3d/textures/GpuTextureView;II)V"},
                {"drawFromBuffers", "(Lcom/mojang/blaze3d/opengl/GlRenderPass;IIILcom/mojang/blaze3d/IndexType;Lcom/mojang/blaze3d/opengl/GlRenderPipeline;II)V"},
                {"executeDraw", "(Lcom/mojang/blaze3d/opengl/GlRenderPass;IIILcom/mojang/blaze3d/IndexType;II)V"},
                {"executeDraws", "(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;Lorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;Ljava/nio/IntBuffer;I)V"},
                {"executeDrawIndirect", "(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;Lcom/mojang/blaze3d/opengl/GlBuffer;JI)V"},
                {"lambda$executeDrawMultiple$0", "(Lcom/mojang/blaze3d/opengl/GlRenderPass;Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"},
                {"submitRenderPass", "()V"},
                {"createFence", "()Lcom/mojang/blaze3d/buffers/GpuFence;"},
                {"close", "()V"}
        };
        requireMethods(shape, methods);

        String validateDraw = ENCODER + ".validateDraw(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;)V";
        requireInvocation(shape, "executeDraw", methods[15][1], validateDraw);
        requireInvocation(shape, "executeDraws", methods[16][1], validateDraw);
        requireInvocation(shape, "executeDrawIndirect", methods[17][1], validateDraw);
        return methods.length;
    }

    private static int verifyDevice() throws IOException {
        ClassShape shape = read("com/mojang/blaze3d/opengl/GlDevice");
        String[][] methods = {
                {"createSampler", "(Lcom/mojang/blaze3d/textures/AddressMode;Lcom/mojang/blaze3d/textures/AddressMode;Lcom/mojang/blaze3d/textures/FilterMode;Lcom/mojang/blaze3d/textures/FilterMode;ILjava/util/OptionalDouble;)Lcom/mojang/blaze3d/textures/GpuSampler;"},
                {"createTexture", "(Ljava/lang/String;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;"},
                {"createTextureView", "(Lcom/mojang/blaze3d/textures/GpuTexture;II)Lcom/mojang/blaze3d/textures/GpuTextureView;"},
                {"createBuffer", "(Ljava/util/function/Supplier;IJ)Lcom/mojang/blaze3d/buffers/GpuBuffer;"},
                {"createBuffer", "(Ljava/util/function/Supplier;ILjava/nio/ByteBuffer;)Lcom/mojang/blaze3d/buffers/GpuBuffer;"},
                {"createTimestampQueryPool", "(I)Lcom/mojang/blaze3d/systems/GpuQueryPool;"},
                {"clearPipelineCache", "()V"},
                {"compileShader", "(Lcom/mojang/blaze3d/opengl/GlDevice$ShaderCompilationKey;Lcom/mojang/blaze3d/shaders/ShaderSource;)Lcom/mojang/blaze3d/opengl/GlShaderModule;"},
                {"compilePipeline", "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/blaze3d/shaders/ShaderSource;)Lcom/mojang/blaze3d/opengl/GlRenderPipeline;"},
                {"close", "()V"}
        };
        requireMethods(shape, methods);
        return methods.length;
    }

    private static int verifyTransientMemory() throws IOException {
        String[][] persistentMethods = {
                {"allocateStaging", "(JJIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice$MappedView;"},
                {"allocateGpuMapped", "(JJIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice$MappedView;"},
                {"allocateGpu", "(JJIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"}
        };
        requireMethods(read("com/mojang/blaze3d/opengl/GlTransientMemory$PersistentMapping"), persistentMethods);

        String[][] fallbackMethods = {
                {"allocateGlBlock", "(J)Lcom/mojang/blaze3d/opengl/GlTransientMemory$Fallback$GlAllocation;"},
                {"allocateStaging", "(JJIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice$MappedView;"},
                {"allocateGpu", "(JJIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"},
                {"uploadGpu", "(Ljava/util/List;JIJJ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"},
                {"multiUploadGpu", "(Ljava/util/List;JI)Ljava/util/List;"}
        };
        requireMethods(read("com/mojang/blaze3d/opengl/GlTransientMemory$Fallback"), fallbackMethods);
        requireMethods(read("com/mojang/blaze3d/opengl/GlQueryPool"),
                new String[][]{{"writeTimestamp", "(I)V"}});
        return persistentMethods.length + fallbackMethods.length + 1;
    }

    private static int verifyRenderPass() throws IOException {
        ClassShape shape = read("com/mojang/blaze3d/opengl/GlRenderPass");
        String[][] methods = {
                {"setPipeline", "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"},
                {"bindTexture", "(Ljava/lang/String;Lcom/mojang/blaze3d/textures/GpuTextureView;Lcom/mojang/blaze3d/textures/GpuSampler;)V"},
                {"setUniform", "(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBuffer;)V"},
                {"setUniform", "(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"},
                {"enableScissor", "(IIII)V"},
                {"disableScissor", "()V"},
                {"setVertexBuffer", "(ILcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"},
                {"setIndexBuffer", "(Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/IndexType;)V"}
        };
        requireMethods(shape, methods);
        requireFields(shape, new String[][]{
                {"pipeline", "Lcom/mojang/blaze3d/opengl/GlRenderPipeline;"},
                {"vertexBuffers", "[Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"},
                {"indexBuffer", "Lcom/mojang/blaze3d/buffers/GpuBuffer;"},
                {"indexType", "Lcom/mojang/blaze3d/IndexType;"},
                {"uniforms", "Ljava/util/HashMap;"},
                {"samplers", "Ljava/util/HashMap;"},
                {"colorAttachmentCount", "I"},
                {"hasDepthTexture", "Z"}
        });

        ClassShape directBuffer = read("com/mojang/blaze3d/opengl/GlBuffer$Direct");
        requireMethods(directBuffer, new String[][]{
                {"map", "(JJZZ)Lcom/mojang/blaze3d/buffers/GpuBufferSlice$MappedView;"},
                {"close", "()V"}
        });
        requireFields(directBuffer, new String[][]{{"mappedBuffer", "Ljava/nio/ByteBuffer;"}});
        return methods.length + 2;
    }

    private static int verifyMappedView() throws IOException {
        ClassShape shape = read("com/mojang/blaze3d/buffers/GpuBufferSlice$MappedView");
        requireMethods(shape, new String[][]{{"close", "()V"}});
        requireInvocation(shape, "close", "()V", "java/lang/Runnable.run()V");
        requireMethods(read("com/mojang/blaze3d/vertex/StagingBuffer"), new String[][]{
                {"tryAppend", "(Ljava/nio/ByteBuffer;)Lcom/mojang/blaze3d/vertex/StagingBuffer$BufferHandle;"}
        });
        requireFields(read("com/mojang/blaze3d/vertex/StagingBuffer$BufferHandle"), new String[][]{
                {"offset", "I"}, {"size", "I"}, {"this$0", "Lcom/mojang/blaze3d/vertex/StagingBuffer;"}
        });
        requireFields(read("com/mojang/blaze3d/vertex/StagingBuffer$PersistentlyMapped"), new String[][]{
                {"currentMappedView", "Lcom/mojang/blaze3d/buffers/GpuBufferSlice$MappedView;"}
        });
        return 5;
    }

    private static int verifyFrameFactTargets() throws IOException {
        requireMethods(read("net/minecraft/client/renderer/LevelRenderer"), new String[][]{
                {"render", "(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"}
        });
        requireMethods(read("net/minecraft/client/renderer/fog/FogRenderer"), new String[][]{
                {"setupFog", "(Lnet/minecraft/client/Camera;ILnet/minecraft/client/DeltaTracker;FLnet/minecraft/client/multiplayer/ClientLevel;)Lnet/minecraft/client/renderer/fog/FogData;"}
        });
        requireMethods(read("com/mojang/blaze3d/opengl/GlProgram"), new String[][]{
                {"setupBindGroupLayouts", "(Ljava/util/List;)V"}
        });
        return 3;
    }

    private static ClassShape read(String internalName) throws IOException {
        String resource = internalName + ".class";
        try (InputStream input = MixinTargetBytecodeSelfTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new AssertionError("Missing target class resource: " + resource);
            ClassShape shape = new ClassShape();
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public FieldVisitor visitField(int access, String name, String descriptor, String signature,
                        Object value) {
                    shape.fields.add(name + descriptor);
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    String methodKey = name + descriptor;
                    shape.methods.add(methodKey);
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String invokedName,
                                String invokedDescriptor, boolean isInterface) {
                            shape.invocations.computeIfAbsent(methodKey, ignored -> new HashSet<>())
                                    .add(owner + "." + invokedName + invokedDescriptor);
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return shape;
        }
    }

    private static void requireMethods(ClassShape shape, String[][] methods) {
        for (String[] method : methods) {
            String key = method[0] + method[1];
            if (!shape.methods.contains(key)) throw new AssertionError("Missing mixin target method: " + key);
        }
    }

    private static void requireFields(ClassShape shape, String[][] fields) {
        for (String[] field : fields) {
            String key = field[0] + field[1];
            if (!shape.fields.contains(key)) throw new AssertionError("Missing mixin shadow field: " + key);
        }
    }

    private static void requireInvocation(ClassShape shape, String method, String descriptor, String invocation) {
        Set<String> invocations = shape.invocations.getOrDefault(method + descriptor, Set.of());
        if (!invocations.contains(invocation)) {
            throw new AssertionError("Missing injection invocation " + invocation + " in " + method + descriptor);
        }
    }

    private static final class ClassShape {
        private final Set<String> methods = new HashSet<>();
        private final Set<String> fields = new HashSet<>();
        private final Map<String, Set<String>> invocations = new HashMap<>();
    }
}
