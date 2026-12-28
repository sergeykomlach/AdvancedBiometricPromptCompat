import java.io.IOException;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.objectweb.asm.tree.*;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class AndroidApiTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void missingClassesJarIdentifiesTheInvalidArtifact() throws IOException {
        var file = temp.newFile("empty.aar").toPath();
        try (var zip = new ZipOutputStream(java.nio.file.Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zip.closeEntry();
        }
        IOException error = assertThrows(IOException.class, () -> AndroidApi.read(file));
        assertTrue(error.getMessage().contains("classes.jar"));
        assertTrue(error.getMessage().contains("empty.aar"));
    }

    private static ClassNode owner() {
        ClassNode node = new ClassNode();
        node.name = "example/Api";
        node.superName = "java/lang/Object";
        node.access = ACC_PUBLIC;
        return node;
    }

    private static Set<String> surface(ClassNode node) {
        Set<String> result = new TreeSet<>();
        AndroidApi.collect(node, Map.of(node.name, node), result);
        return result;
    }

    @Test public void changesToExistingMembersCannotBeHiddenByNewOverloads() {
        ClassNode node = owner();
        MethodNode original = new MethodNode(ACC_PUBLIC, "start", "(I)V", null, null);
        node.methods.add(original);
        Set<String> before = surface(node);
        assertTrue(before.contains("M example/Api start(I)V 1"));
        node.methods.add(new MethodNode(ACC_PUBLIC, "start", "(J)V", null, null));
        assertTrue(AndroidApi.compare(before, surface(node)).isEmpty());
        original.access = ACC_PRIVATE;
        assertEquals(1, AndroidApi.compare(before, surface(node)).size());
    }

    @Test public void genericSignatureAndStaticChangesAreDetected() {
        ClassNode node = owner();
        FieldNode field = new FieldNode(ACC_PUBLIC, "entries", "Ljava/util/List;",
                "Ljava/util/List<Ljava/lang/String;>;", null);
        node.fields.add(field);
        Set<String> before = surface(node);
        field.signature = "Ljava/util/List<Ljava/lang/Integer;>;";
        assertFalse(AndroidApi.compare(before, surface(node)).isEmpty());
        field.signature = "Ljava/util/List<Ljava/lang/String;>;";
        field.access |= ACC_STATIC;
        assertFalse(AndroidApi.compare(before, surface(node)).isEmpty());
    }

    @Test public void defaultDispatchAndInterfaceEvolutionAreChecked() {
        ClassNode node = owner();
        node.access |= ACC_ABSTRACT | ACC_INTERFACE;
        node.methods.add(new MethodNode(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC,
                "start$default", "(I)V", null, null));
        Set<String> before = surface(node);
        node.methods.clear();
        assertFalse(AndroidApi.compare(before, surface(node)).isEmpty());
        Set<String> emptyInterface = surface(node);
        node.methods.add(new MethodNode(ACC_PUBLIC | ACC_ABSTRACT, "callback", "()V", null, null));
        assertFalse(AndroidApi.compare(emptyInterface, surface(node)).isEmpty());
        assertTrue(AndroidApi.compare(Set.of(), surface(node)).isEmpty());
    }

    @Test public void localAndPrivateNestedClassesAreExcluded() {
        ClassNode node = owner();
        node.outerClass = "example/Screen";
        assertTrue(surface(node).isEmpty());
        node.outerClass = null;
        node.innerClasses.add(new InnerClassNode(node.name, "example/Screen", "Api", ACC_PRIVATE));
        assertTrue(surface(node).isEmpty());
    }
}
