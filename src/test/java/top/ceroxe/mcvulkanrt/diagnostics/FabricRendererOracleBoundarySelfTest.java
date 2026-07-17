package top.ceroxe.mcvulkanrt.diagnostics;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import top.ceroxe.mcvulkanrt.renderer.oracle.OracleBaselineManifest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;

/** Read-only ABI audit for the exact deployed Fabric renderer boundary. */
public final class FabricRendererOracleBoundarySelfTest {
    private static final Path DEPLOYED_FABRIC_API = Path.of(
            "D:\\local专用\\soft\\games\\mc\\HMCL\\.minecraft\\versions\\26.2-RT-TEST"
                    + "\\mods\\fabric-api-0.154.0+26.2.jar"
    );
    private static final String DEPLOYED_SHA256 =
            "84A5399DFD1096295450DFDBD535693453962F51FA20A8C15855DD1E69A73ADC";
    private static final String RENDERER_MODULE_PREFIX =
            "META-INF/jars/fabric-renderer-api-v1-";
    private static final String INDIGO_MODULE_PREFIX =
            "META-INF/jars/fabric-renderer-indigo-";
    private static final String SECTION_COMPILER_MIXIN =
            "net/fabricmc/fabric/mixin/client/renderer/block/render/SectionCompilerMixin.class";
    private static final String RENDERER_OWNER =
            "net/fabricmc/fabric/api/client/renderer/v1/Renderer";
    private static final String QUAD_EMITTER_DESCRIPTOR =
            "(Ljava/util/function/Consumer;)Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadEmitter;";
    private static final String ALT_RENDERER_OWNER =
            "net/fabricmc/fabric/api/client/renderer/v1/render/AltModelBlockRenderer";
    private static final String ALT_TESSELATE_DESCRIPTOR =
            "(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadEmitter;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                    + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";
    private static final String MIXIN_DESCRIPTOR = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String MODIFY_ARG_DESCRIPTOR =
            "Lorg/spongepowered/asm/mixin/injection/ModifyArg;";
    private static final String WRAP_OPERATION_DESCRIPTOR =
            "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";

    private FabricRendererOracleBoundarySelfTest() {
    }

    public static void main(String[] args) throws Exception {
        require(Files.isRegularFile(DEPLOYED_FABRIC_API),
                "missing deployed Fabric API: " + DEPLOYED_FABRIC_API);
        require(DEPLOYED_SHA256.equals(OracleBaselineManifest.sha256(DEPLOYED_FABRIC_API)),
                "deployed Fabric API hash changed; re-audit its renderer ABI");

        Map<String, byte[]> outer = readJar(Files.newInputStream(DEPLOYED_FABRIC_API));
        byte[] rendererModule = uniqueNestedModule(outer, RENDERER_MODULE_PREFIX);
        byte[] indigoModule = uniqueNestedModule(outer, INDIGO_MODULE_PREFIX);
        Map<String, byte[]> renderer = readJar(new ByteArrayInputStream(rendererModule));
        Map<String, byte[]> indigo = readJar(new ByteArrayInputStream(indigoModule));

        auditFabricSectionCompiler(renderer);
        auditPublicQuadContract(renderer);
        auditIndigoFinalConsumer(indigo);
        auditMcvulkanrtMixin();
        System.out.println("FabricRendererOracleBoundarySelfTest passed: fabricApiSha256=" + DEPLOYED_SHA256);
    }

    private static void auditFabricSectionCompiler(Map<String, byte[]> renderer) {
        ClassNode node = classNode(required(renderer, SECTION_COMPILER_MIXIN));
        AnnotationNode mixin = annotation(node, MIXIN_DESCRIPTOR);
        require(mixin != null, "Fabric SectionCompiler boundary must remain a Mixin");
        require(intValue(mixin, "priority", 1000) > 900,
                "Fabric SectionCompiler mixin must run before MCVulkanRT priority 900");
        require(countCalls(node, RENDERER_OWNER, "quadEmitter", QUAD_EMITTER_DESCRIPTOR) == 1,
                "Fabric SectionCompiler must create exactly one final quad consumer");
        require(countCalls(node, ALT_RENDERER_OWNER, "tesselateBlock", ALT_TESSELATE_DESCRIPTOR) == 1,
                "Fabric SectionCompiler must delegate through exactly one AltModel block call");
    }

    private static void auditPublicQuadContract(Map<String, byte[]> renderer) {
        ClassNode quadView = classNode(required(
                renderer,
                "net/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView.class"
        ));
        requireMethod(quadView, "chunkLayer", "()Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;");
        requireMethod(quadView, "lightFace", "()Lnet/minecraft/core/Direction;");
        for (String coordinate : List.of("x", "y", "z", "u", "v")) {
            requireMethod(quadView, coordinate, "(I)F");
        }
        requireMethod(quadView, "color", "(I)I");
        requireMethod(quadView, "lightmap", "(I)I");
    }

    private static void auditIndigoFinalConsumer(Map<String, byte[]> indigo) {
        ClassNode emitter = classNode(required(
                indigo,
                "net/fabricmc/fabric/impl/client/indigo/renderer/IndigoRenderer$1.class"
        ));
        MethodNode emitDirectly = method(emitter, "emitDirectly", "()V");
        require(emitDirectly != null, "Indigo final emitter method changed");
        int accepts = 0;
        for (AbstractInsnNode instruction : emitDirectly.instructions) {
            if (instruction instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKEINTERFACE
                    && "java/util/function/Consumer".equals(call.owner)
                    && "accept".equals(call.name)
                    && "(Ljava/lang/Object;)V".equals(call.desc)) {
                accepts++;
            }
        }
        require(accepts == 1, "Indigo emitDirectly must invoke its final consumer exactly once");
    }

    private static void auditMcvulkanrtMixin() throws IOException {
        String resource = "top/ceroxe/mcvulkanrt/mixin/SectionCompilerOracleMixin.class";
        ClassLoader loader = FabricRendererOracleBoundarySelfTest.class.getClassLoader();
        try (InputStream input = loader.getResourceAsStream(resource)) {
            require(input != null, "compiled MCVulkanRT SectionCompiler Oracle mixin is missing");
            ClassNode node = classNode(input.readAllBytes());
            AnnotationNode mixin = annotation(node, MIXIN_DESCRIPTOR);
            require(mixin != null && intValue(mixin, "priority", 1000) == 900,
                    "MCVulkanRT SectionCompiler Oracle mixin priority must remain 900");
            requireInjector(node, MODIFY_ARG_DESCRIPTOR, RENDERER_OWNER, "quadEmitter", QUAD_EMITTER_DESCRIPTOR);
            requireInjector(node, WRAP_OPERATION_DESCRIPTOR, ALT_RENDERER_OWNER, "tesselateBlock", ALT_TESSELATE_DESCRIPTOR);
        }
    }

    private static void requireInjector(
            ClassNode node,
            String annotationDescriptor,
            String owner,
            String name,
            String descriptor
    ) {
        String expectedTarget = "L" + owner + ";" + name + descriptor;
        boolean found = node.methods.stream().anyMatch(method -> {
            AnnotationNode injector = annotation(method, annotationDescriptor);
            if (injector == null || !listValue(injector, "method").contains("*")
                    || intValue(injector, "require", -1) != 0) {
                return false;
            }
            return annotationValues(injector, "at").stream().anyMatch(at ->
                    "INVOKE".equals(stringValue(at, "value"))
                            && expectedTarget.equals(stringValue(at, "target"))
            );
        });
        require(found, "missing stable Oracle injector for " + expectedTarget);
    }

    private static int countCalls(ClassNode node, String owner, String name, String descriptor) {
        int count = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call
                        && owner.equals(call.owner) && name.equals(call.name) && descriptor.equals(call.desc)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static void requireMethod(ClassNode node, String name, String descriptor) {
        require(method(node, name, descriptor) != null,
                "Fabric QuadView ABI missing " + name + descriptor);
    }

    private static MethodNode method(ClassNode node, String name, String descriptor) {
        return node.methods.stream()
                .filter(candidate -> name.equals(candidate.name) && descriptor.equals(candidate.desc))
                .findFirst()
                .orElse(null);
    }

    private static ClassNode classNode(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    private static AnnotationNode annotation(List<AnnotationNode> annotations, String descriptor) {
        if (annotations == null) {
            return null;
        }
        return annotations.stream().filter(value -> descriptor.equals(value.desc)).findFirst().orElse(null);
    }

    private static AnnotationNode annotation(ClassNode node, String descriptor) {
        AnnotationNode visible = annotation(node.visibleAnnotations, descriptor);
        return visible != null ? visible : annotation(node.invisibleAnnotations, descriptor);
    }

    private static AnnotationNode annotation(MethodNode method, String descriptor) {
        AnnotationNode visible = annotation(method.visibleAnnotations, descriptor);
        return visible != null ? visible : annotation(method.invisibleAnnotations, descriptor);
    }

    private static Object value(AnnotationNode annotation, String name) {
        if (annotation == null || annotation.values == null) {
            return null;
        }
        for (int index = 0; index < annotation.values.size(); index += 2) {
            if (name.equals(annotation.values.get(index))) {
                return annotation.values.get(index + 1);
            }
        }
        return null;
    }

    private static int intValue(AnnotationNode annotation, String name, int fallback) {
        Object value = value(annotation, name);
        return value instanceof Integer integer ? integer : fallback;
    }

    private static String stringValue(AnnotationNode annotation, String name) {
        Object value = value(annotation, name);
        return value instanceof String string ? string : null;
    }

    private static AnnotationNode annotationValue(AnnotationNode annotation, String name) {
        Object value = value(annotation, name);
        return value instanceof AnnotationNode nested ? nested : null;
    }

    private static List<AnnotationNode> annotationValues(AnnotationNode annotation, String name) {
        Object value = value(annotation, name);
        if (value instanceof AnnotationNode nested) {
            return List.of(nested);
        }
        if (value instanceof List<?> list) {
            return list.stream()
                    .filter(AnnotationNode.class::isInstance)
                    .map(AnnotationNode.class::cast)
                    .toList();
        }
        return List.of();
    }

    private static List<?> listValue(AnnotationNode annotation, String name) {
        Object value = value(annotation, name);
        return value instanceof List<?> list ? list : List.of();
    }

    private static byte[] uniqueNestedModule(Map<String, byte[]> outer, String prefix) {
        List<Map.Entry<String, byte[]>> matches = outer.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix) && entry.getKey().endsWith(".jar"))
                .toList();
        require(matches.size() == 1, "expected one deployed nested module for " + prefix + ", found " + matches.size());
        return matches.getFirst().getValue();
    }

    private static byte[] required(Map<String, byte[]> entries, String name) {
        byte[] value = entries.get(name);
        require(value != null, "missing deployed Fabric class " + name);
        return value;
    }

    private static Map<String, byte[]> readJar(InputStream source) throws IOException {
        try (InputStream input = source; JarInputStream jar = new JarInputStream(input)) {
            java.util.LinkedHashMap<String, byte[]> entries = new java.util.LinkedHashMap<>();
            for (JarEntry entry; (entry = jar.getNextJarEntry()) != null; ) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), jar.readAllBytes());
                }
            }
            return Map.copyOf(entries);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
