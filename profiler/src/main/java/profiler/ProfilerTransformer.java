package profiler;

import java.io.ByteArrayInputStream;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;

import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;

public final class ProfilerTransformer implements ClassFileTransformer {

    private final List<String> packagePrefixes;

    public ProfilerTransformer(List<String> packagePrefixes) {
        this.packagePrefixes = List.copyOf(packagePrefixes);
    }

    @Override
    public byte[] transform(ClassLoader loader,
                            String binaryName,
                            Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain,
                            byte[] classfileBuffer) {
        if (binaryName == null) {
            return null;
        }

        String canonicalName = binaryName.replace('/', '.');

        if (canonicalName.startsWith("profiler.")) {
            return null;
        }

        if (!matchesAnyPrefix(canonicalName)) {
            return null;
        }

        try {
            ClassPool classPool = new ClassPool(true);
            CtClass ctClass = classPool.makeClass(new ByteArrayInputStream(classfileBuffer));

            for (CtMethod method : ctClass.getDeclaredMethods()) {
                if (method.isEmpty()) {
                    continue;
                }
                String name = method.getName();
                if ("<clinit>".equals(name) || "<init>".equals(name)) {
                    continue;
                }

                String fqn = ctClass.getName() + "#" + name;
                method.insertBefore("profiler.Profiler.enter(\"" + fqn + "\");");
                method.insertAfter("profiler.Profiler.exit(\"" + fqn + "\");", true);
            }

            byte[] result = ctClass.toBytecode();
            ctClass.detach();
            return result;
        } catch (Exception e) {
            System.err.println("[Profiler] Skipping " + canonicalName + ": " + e.getMessage());
            return null;
        }
    }

    private boolean matchesAnyPrefix(String canonicalName) {
        for (String prefix : packagePrefixes) {
            if ("DEFAULT_PKG".equals(prefix)) {
                if (!canonicalName.contains(".")) {
                    return true;
                }
            } else if (canonicalName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
