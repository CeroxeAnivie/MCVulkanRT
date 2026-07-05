package top.ceroxe.mcvulkanrt.diagnostics;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Objects;

record TargetMethod(
        String label,
        String ownerClassName,
        String methodName,
        String returnClassName,
        String[] parameterClassNames
) {
    static TargetMethod of(
            String label,
            String ownerClassName,
            String methodName,
            String returnClassName,
            String... parameterClassNames
    ) {
        return new TargetMethod(label, ownerClassName, methodName, returnClassName, parameterClassNames);
    }

    TargetMethod {
        label = Objects.requireNonNull(label, "label");
        ownerClassName = Objects.requireNonNull(ownerClassName, "ownerClassName");
        methodName = Objects.requireNonNull(methodName, "methodName");
        returnClassName = Objects.requireNonNull(returnClassName, "returnClassName");
        parameterClassNames = Objects.requireNonNull(parameterClassNames, "parameterClassNames").clone();
    }

    HookSignatureReport.Entry audit(ClassLoader loader) {
        try {
            Class<?> owner = resolveClass(ownerClassName, loader);
            Class<?> returnType = resolveClass(returnClassName, loader);
            Class<?>[] parameterTypes = new Class<?>[parameterClassNames.length];
            for (int index = 0; index < parameterClassNames.length; index++) {
                parameterTypes[index] = resolveClass(parameterClassNames[index], loader);
            }

            Method method = owner.getDeclaredMethod(methodName, parameterTypes);
            if (!method.getReturnType().equals(returnType)) {
                return missing("return type is " + method.getReturnType().getName()
                        + ", expected " + returnType.getName());
            }
            return present("descriptor=" + descriptor());
        } catch (ReflectiveOperationException | LinkageError ex) {
            return missing(ex.getClass().getSimpleName() + ": " + String.valueOf(ex.getMessage()));
        }
    }

    String descriptor() {
        return ownerClassName + "#" + methodName + "("
                + String.join(",", parameterClassNames) + "):" + returnClassName;
    }

    private HookSignatureReport.Entry present(String detail) {
        return new HookSignatureReport.Entry(label, ownerClassName, methodName, true, detail);
    }

    private HookSignatureReport.Entry missing(String detail) {
        return new HookSignatureReport.Entry(label, ownerClassName, methodName, false, detail);
    }

    private static Class<?> resolveClass(String className, ClassLoader loader) throws ClassNotFoundException {
        return switch (className) {
            case "boolean" -> boolean.class;
            case "byte" -> byte.class;
            case "char" -> char.class;
            case "short" -> short.class;
            case "int" -> int.class;
            case "long" -> long.class;
            case "float" -> float.class;
            case "double" -> double.class;
            case "void" -> void.class;
            default -> Class.forName(className, false, loader);
        };
    }

    @Override
    public String toString() {
        return "TargetMethod{"
                + "label='" + label + '\''
                + ", descriptor='" + descriptor() + '\''
                + ", parameterClassNames=" + Arrays.toString(parameterClassNames)
                + '}';
    }
}
