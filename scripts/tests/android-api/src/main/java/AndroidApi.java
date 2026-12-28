import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.zip.ZipFile;

import kotlin.Metadata;
import kotlin.metadata.*;
import kotlin.metadata.jvm.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Compare the library's own JVM classes in the release AAR, independent of the build classpath. */
public final class AndroidApi {
    static final List<String> PREVIOUS = List.of("biometric", "common", "biometric-api", "biometric-ktx",
            "biometric-custom-face-tf", "biometric-custom-voice", "biometric-sherpa-onnx", "biometric-zkfinger");
    static final List<String> NEW = List.of("biometric-bridge", "biometric-compose", "biometric-custom-behavior",
            "biometric-custom-behavior-litert");
    private static final Set<String> VENDOR = Set.of("biometric-zkfinger", "biometric-sherpa-onnx");

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        boolean portable = Boolean.parseBoolean(args[1]);
        List<String> modules = new ArrayList<>(PREVIOUS);
        modules.addAll(NEW);
        int errors = 0;
        for (String module : modules) {
            if (portable && VENDOR.contains(module)) continue;
            Path baseline = Path.of("api", module + ".api");
            Path candidate = root.resolve(module + "/build/outputs/aar/" + module + "-release.aar");
            if (args.length == 3) {
                // Recording is explicit, never part of check. Do not replace existing baselines.
                Path source = PREVIOUS.contains(module)
                        ? Path.of(args[2], module + "-2.4.rc-56.aar") : candidate;
                Files.createDirectories(baseline.getParent());
                Files.write(baseline, read(source), StandardOpenOption.CREATE_NEW);
            }
            Set<String> before = new TreeSet<>(Files.readAllLines(baseline));
            if (before.isEmpty()) throw new IOException("Empty baseline " + baseline);
            Set<String> after = read(candidate);
            List<String> issues = compare(before, after);
            System.out.printf("%s: %d -> %d entries, %d incompatible%n", module, before.size(), after.size(), issues.size());
            for (String issue : issues) System.err.println(module + " " + issue);
            errors += issues.size();
        }
        if (errors != 0) throw new IllegalStateException(errors + " incompatible Android API changes");
    }

    static List<String> compare(Set<String> before, Set<String> after) {
        List<String> errors = new ArrayList<>();
        Set<String> existing = new HashSet<>();
        for (String line : before) {
            if (line.startsWith("C ")) existing.add(line.split(" ")[1]);
            if (!after.contains(line)) errors.add("removed or changed: " + line);
        }
        for (String line : after) {
            if (line.startsWith("A ") && !before.contains(line) && existing.contains(line.split(" ")[1])) {
                errors.add("new abstract method: " + line);
            }
        }
        return errors;
    }

    private static JarInputStream classesJar(ZipFile aar) throws IOException {
        var entry = aar.getEntry("classes.jar");
        if (entry == null) throw new IOException("Missing classes.jar in " + aar.getName());
        return new JarInputStream(aar.getInputStream(entry));
    }

    static Set<String> read(Path file) throws IOException {
        Set<String> result = new TreeSet<>();
        try (ZipFile aar = new ZipFile(file.toFile());
             JarInputStream jar = classesJar(aar)) {
            Map<String,ClassNode> classes = new HashMap<>();
            for (JarEntry e; (e = jar.getNextJarEntry()) != null; ) {
                if (!e.getName().endsWith(".class")) continue;
                ClassNode node = new ClassNode();
                new ClassReader(jar).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                if (classes.put(node.name, node) != null) throw new IOException("Duplicate class " + node.name);
            }
            for (ClassNode node : classes.values()) collect(node, classes, result);
        }
        if (result.isEmpty()) throw new IOException("No public classes in " + file);
        return result;
    }

    private static boolean visible(int access) {
        return (access & (ACC_PUBLIC | ACC_PROTECTED)) != 0;
    }

    private static boolean exposed(Visibility visibility) {
        return visibility == Visibility.PUBLIC || visibility == Visibility.PROTECTED;
    }

    // Use the Kotlin visibility contract too. An internal Kotlin class can be public in a DEX.
    private static KotlinClassMetadata metadata(ClassNode node) {
        if (node.visibleAnnotations == null) return null;
        for (AnnotationNode annotation : node.visibleAnnotations) {
            if (!annotation.desc.equals("Lkotlin/Metadata;")) continue;
            Map<String,Object> v = new HashMap<>();
            for (int i = 0; i < annotation.values.size(); i += 2)
                v.put((String)annotation.values.get(i), annotation.values.get(i+1));
            int[] version = ((List<?>)v.get("mv")).stream().mapToInt(it -> (Integer)it).toArray();
            Metadata m = JvmMetadataUtil.Metadata((Integer)v.get("k"), version,
                    strings(v.get("d1")), strings(v.get("d2")), (String)v.get("xs"),
                    (String)v.get("pn"), (Integer)v.get("xi"));
            return KotlinClassMetadata.readLenient(m);
        }
        return null;
    }

    private static String[] strings(Object list) {
        return list == null ? null : ((List<?>)list).toArray(String[]::new);
    }

    private static boolean publicClass(ClassNode node, Map<String,ClassNode> classes) {
        if (node.outerClass != null || (node.access & ACC_SYNTHETIC) != 0) return false;
        int access = node.access;
        for (InnerClassNode inner : node.innerClasses) {
            if (!node.name.equals(inner.name)) continue;
            access = inner.access;
            if (inner.outerName != null && classes.containsKey(inner.outerName)
                    && !publicClass(classes.get(inner.outerName), classes)) return false;
        }
        return visible(access) && (!(metadata(node) instanceof KotlinClassMetadata.Class k)
                || exposed(Attributes.getVisibility(k.getKmClass())));
    }

    private static Set<JvmMemberSignature> hidden(KotlinClassMetadata m) {
        Set<JvmMemberSignature> hidden = new HashSet<>();
        KmDeclarationContainer declarations;
        if (m instanceof KotlinClassMetadata.Class klass) {
            declarations = klass.getKmClass();
            for (KmConstructor c : klass.getKmClass().getConstructors())
                if (!exposed(Attributes.getVisibility(c))) hidden.add(JvmExtensionsKt.getSignature(c));
        } else if (m instanceof KotlinClassMetadata.FileFacade file) declarations = file.getKmPackage();
        else if (m instanceof KotlinClassMetadata.MultiFileClassPart part) declarations = part.getKmPackage();
        else return hidden;
        for (KmFunction f : declarations.getFunctions())
            if (!exposed(Attributes.getVisibility(f))) hidden.add(JvmExtensionsKt.getSignature(f));
        for (KmProperty p : declarations.getProperties()) {
            if (!exposed(Attributes.getVisibility(p))) hidden.add(JvmExtensionsKt.getFieldSignature(p));
            if (!exposed(Attributes.getVisibility(p.getGetter()))) hidden.add(JvmExtensionsKt.getGetterSignature(p));
            if (p.getSetter() != null && !exposed(Attributes.getVisibility(p.getSetter())))
                hidden.add(JvmExtensionsKt.getSetterSignature(p));
        }
        return hidden;
    }

    static void collect(ClassNode node, Map<String,ClassNode> classes, Set<String> result) {
        if (!publicClass(node, classes)) return;
        Set<JvmMemberSignature> hidden = hidden(metadata(node));
        List<String> members = new ArrayList<>();
        for (FieldNode f : node.fields) {
            if (!visible(f.access) || (f.access & ACC_SYNTHETIC) != 0 ||
                    hidden.contains(new JvmFieldSignature(f.name, f.desc))) continue;
            members.add("F " + node.name + " " + f.name + " " + f.desc + flags(f.access, f.signature));
        }
        for (MethodNode m : node.methods) {
            if (!visible(m.access) || hidden.contains(new JvmMethodSignature(m.name, m.desc))) continue;
            // Preserve bridges, Kotlin default arguments and default constructors used by compiled clients.
            if ((m.access & ACC_SYNTHETIC) != 0 && (m.access & ACC_BRIDGE) == 0 &&
                    !m.name.endsWith("$default") && !m.name.equals("<init>")) continue;
            String kind = (m.access & ACC_ABSTRACT) != 0 ? "A " : "M ";
            members.add(kind + node.name + " " + m.name + m.desc + flags(m.access, m.signature));
        }
        if (members.isEmpty() && metadata(node) instanceof KotlinClassMetadata.FileFacade) return;
        result.add("C " + node.name + " " + node.superName + " " + String.join(",", node.interfaces)
                + flags(node.access, node.signature));
        result.addAll(members);
    }

    private static String flags(int access, String signature) {
        return " " + (access & (ACC_PUBLIC | ACC_PROTECTED | ACC_FINAL | ACC_STATIC | ACC_ABSTRACT | ACC_INTERFACE))
                + (signature == null ? "" : " " + signature);
    }
}
