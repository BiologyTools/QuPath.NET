import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipFile;

import jdk.internal.org.objectweb.asm.AnnotationVisitor;
import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.FieldVisitor;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import jdk.internal.org.objectweb.asm.Opcodes;

public class IkvmActionAnnotations {
    private static final String PREFIX = "Lqupath/lib/gui/ActionTools$";
    private static final int ASM = Opcodes.ASM7;
    private final TreeMap<String, String> annotations = new TreeMap<>();

    public static void main(String[] args) throws Exception {
        var tool = new IkvmActionAnnotations();
        try (var jars = Files.list(Path.of(args[0]))) {
            for (var jar : jars.filter(path -> path.getFileName().toString().startsWith("qupath-")).toList())
                tool.read(jar);
        }
        tool.write(Path.of(args[0]).resolve("qupath-ikvm-action-annotations.jar"));
    }

    private void read(Path jar) throws Exception {
        try (var zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().startsWith("qupath/") || !entry.getName().endsWith(".class"))
                    continue;
                try (var input = zip.getInputStream(entry)) {
                    var reader = new ClassReader(input);
                    var className = reader.getClassName().replace('/', '.');
                    reader.accept(visitor(className), ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
            }
        }
    }

    private ClassVisitor visitor(String className) {
        return new ClassVisitor(ASM) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return annotation(className, descriptor, visible);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                return new FieldVisitor(ASM) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                        return annotation(className + "#" + name, descriptor, visible);
                    }
                };
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(ASM) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                        return annotation(className + "#" + name + descriptor, annotationDescriptor, visible);
                    }
                };
            }
        };
    }

    private AnnotationVisitor annotation(String member, String descriptor, boolean visible) {
        if (!visible)
            return null;
        if (descriptor.equals("Ljava/lang/Deprecated;")) {
            annotations.put(member + "@Deprecated", "");
            return null;
        }
        if (!descriptor.startsWith(PREFIX))
            return null;
        var key = member + "@" + descriptor.substring(PREFIX.length(), descriptor.length() - 1);
        annotations.put(key, "");
        return new AnnotationVisitor(ASM) {
            @Override
            public void visit(String name, Object value) {
                annotations.put(key, value.toString());
            }

            @Override
            public void visitEnum(String name, String descriptor, String value) {
                annotations.put(key, value);
            }
        };
    }

    private void write(Path jar) throws Exception {
        try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
            var entry = new JarEntry("qupath/lib/gui/ikvm-action-annotations.bin");
            entry.setTime(0);
            output.putNextEntry(entry);
            var data = new DataOutputStream(output);
            data.writeInt(annotations.size());
            for (var annotation : annotations.entrySet()) {
                data.writeUTF(annotation.getKey());
                data.writeUTF(annotation.getValue());
            }
            output.closeEntry();
        }
    }
}
