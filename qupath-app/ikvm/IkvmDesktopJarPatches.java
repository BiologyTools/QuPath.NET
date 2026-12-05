import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.ClassWriter;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import jdk.internal.org.objectweb.asm.Opcodes;
import jdk.internal.org.objectweb.asm.Type;

public class IkvmDesktopJarPatches {
    private static final String LOADER = "com/sun/glass/utils/NativeLibLoader";
    private static final String REACTFX = "org/reactfx/collection/";
    private static final String NATIVE_EXTRACTOR = "org/scijava/nativelib/BaseJniExtractor";

    public static void main(String[] args) throws Exception {
        patchJar(Path.of(args[0]), LOADER, IkvmDesktopJarPatches::patchLoader);
        patchJar(Path.of(args[1]), REACTFX + "LiveListBase", IkvmDesktopJarPatches::addListListenerMethods);
        patchJar(Path.of(args[2]), NATIVE_EXTRACTOR, IkvmDesktopJarPatches::patchNativeExtractor);
    }

    private static void patchJar(Path jar, String className, UnaryOperator<byte[]> patch) throws Exception {
        Path patched = Files.createTempFile(jar.getParent(), "ikvm-desktop", ".tmp");
        boolean found = false;
        try {
            try (var source = new ZipFile(jar.toFile());
                 var output = new ZipOutputStream(Files.newOutputStream(patched))) {
                var entries = source.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var target = new ZipEntry(entry.getName());
                    if (entry.getTime() >= 0)
                        target.setTime(entry.getTime());
                    output.putNextEntry(target);
                    try (var bytes = source.getInputStream(entry)) {
                        if (entry.getName().equals(className + ".class")) {
                            output.write(patch.apply(bytes.readAllBytes()));
                            found = true;
                        } else
                            bytes.transferTo(output);
                    }
                    output.closeEntry();
                }
            }
            if (!found)
                throw new IllegalStateException("Missing " + className + " in " + jar);
            Files.move(patched, jar, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(patched);
        }
    }

    private static byte[] addListListenerMethods(byte[] bytes) {
        var writer = new ClassWriter(0);
        new ClassReader(bytes).accept(writer, 0);
        // Make LiveList's JavaFX listener defaults explicit for interface dispatch across IKVM assemblies.
        addListenerMethod(writer, "add", "javafx/beans/InvalidationListener", "InvalidationListenerWrapper");
        addListenerMethod(writer, "remove", "javafx/beans/InvalidationListener", "InvalidationListenerWrapper");
        addListenerMethod(writer, "add", "javafx/collections/ListChangeListener", "ChangeListenerWrapper");
        addListenerMethod(writer, "remove", "javafx/collections/ListChangeListener", "ChangeListenerWrapper");
        return writer.toByteArray();
    }

    private static void addListenerMethod(ClassWriter writer, String operation, String listener, String wrapperName) {
        var argument = "L" + listener + ";";
        var wrapper = REACTFX + wrapperName;
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC, operation + "Listener", "(" + argument + ")V", null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitTypeInsn(Opcodes.NEW, wrapper);
        method.visitInsn(Opcodes.DUP);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitMethodInsn(Opcodes.INVOKESPECIAL, wrapper, "<init>", "(Ljavafx/collections/ObservableList;" + argument + ")V", false);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, REACTFX + "LiveList", operation + "QuasiChangeObserver",
                "(L" + REACTFX + "LiveList$QuasiChangeObserver;)V", true);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(5, 2);
        method.visitEnd();
    }

    private static byte[] patchLoader(byte[] bytes) {
        var writer = new ClassWriter(0);
        var replacements = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM7, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM7, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean isInterface) {
                        // All JavaFX classes and native resources share one IKVM assembly.
                        if (owner.equals("java/lang/StackWalker") && method.equals("getCallerClass") && desc.equals("()Ljava/lang/Class;")) {
                            super.visitInsn(Opcodes.POP);
                            super.visitLdcInsn(Type.getObjectType(LOADER));
                            replacements[0]++;
                        } else {
                            super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        }
                    }
                };
            }
        }, 0);
        if (replacements[0] != 2)
            throw new IllegalStateException("Unexpected JavaFX NativeLibLoader layout");
        return writer.toByteArray();
    }

    private static byte[] patchNativeExtractor(byte[] bytes) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        var replacements = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM7, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                var visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!name.equals("extractResource"))
                    return visitor;
                return new MethodVisitor(Opcodes.ASM7, visitor) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean isInterface) {
                        if (opcode == Opcodes.INVOKESTATIC && owner.equals("java/io/File") && method.equals("createTempFile")
                                && desc.equals("(Ljava/lang/String;Ljava/lang/String;)Ljava/io/File;")) {
                            // File.createTempFile needs WinNTFileSystem.getNameMax0, which IKVM17 lacks.
                            super.visitInsn(Opcodes.ICONST_0);
                            super.visitTypeInsn(Opcodes.ANEWARRAY, "java/nio/file/attribute/FileAttribute");
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "createTempFile",
                                    "(Ljava/lang/String;Ljava/lang/String;[Ljava/nio/file/attribute/FileAttribute;)Ljava/nio/file/Path;", false);
                            super.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/nio/file/Path", "toFile", "()Ljava/io/File;", true);
                            replacements[0]++;
                        } else {
                            super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        }
                    }
                };
            }
        }, 0);
        if (replacements[0] != 1)
            throw new IllegalStateException("Unexpected SciJava BaseJniExtractor layout");
        return writer.toByteArray();
    }
}
