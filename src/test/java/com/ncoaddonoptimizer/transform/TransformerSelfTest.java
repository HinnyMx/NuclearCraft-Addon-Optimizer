package com.ncoaddonoptimizer.transform;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/** Bytecode-shape test for the exact transformation strategy used by the coremod. */
public final class TransformerSelfTest {
    private TransformerSelfTest() {
    }

    public static void main(String[] args) {
        byte[] original = makeFixture();
        NCOAddonTransformer transformer = new NCOAddonTransformer();
        byte[] transformed = transformer.transform(
                "nc/handler/ScriptAddonHandler",
                "nc.handler.ScriptAddonHandler",
                original);
        if (transformed == original) {
            throw new AssertionError("Transformer returned the unmodified fixture");
        }

        ClassNode node = new ClassNode(Opcodes.ASM5);
        new ClassReader(transformed).accept(node, 0);
        MethodNode addon = findMethod(node, "copyAddons", "(Ljava/io/File;Ljava/io/File;)V");
        MethodNode construct = findMethod(node, "construct", "()V");

        assertCall(addon, "com/ncoaddonoptimizer/hooks/CopyDirectoryBridge", "copyDirectory", 1);
        assertCall(addon, "com/ncoaddonoptimizer/cache/AddonCopyCache", "beginPass", 1);
        assertCall(addon, "com/ncoaddonoptimizer/cache/AddonCopyCache", "endPass", 1);
        assertCall(addon, "com/ncoaddonoptimizer/cache/AddonCopyCache", "abortPass", 1);
        if (addon.tryCatchBlocks.size() != 1
                || !"java/lang/Throwable".equals(((TryCatchBlockNode) addon.tryCatchBlocks.get(0)).type)) {
            throw new AssertionError("Recursive copyAddons must have a catch-all abort hook");
        }
        assertCall(construct, "com/ncoaddonoptimizer/hooks/CopyDirectoryBridge", "copyDirectory", 1);
        assertCall(construct, "com/ncoaddonoptimizer/hooks/DeleteDirectoryBridge", "deleteDirectory", 1);
        assertCall(construct, "com/ncoaddonoptimizer/cache/AddonCopyCache", "beginPass", 0);
        assertCall(construct, "com/ncoaddonoptimizer/cache/AddonCopyCache", "endPass", 0);
        System.out.println("NCOAddonOptimizer transformer self-test: PASS");
    }

    private static byte[] makeFixture() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                "nc/handler/ScriptAddonHandler", null, "java/lang/Object", null);

        MethodVisitor addon = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "copyAddons", "(Ljava/io/File;Ljava/io/File;)V", null, null);
        addon.visitCode();
        addon.visitVarInsn(Opcodes.ALOAD, 0);
        addon.visitVarInsn(Opcodes.ALOAD, 1);
        addon.visitMethodInsn(Opcodes.INVOKESTATIC, "org/apache/commons/io/FileUtils",
                "copyDirectory", "(Ljava/io/File;Ljava/io/File;)V", false);
        // A recursive same-name call tests that argument-bearing overloads are instrumented.
        addon.visitVarInsn(Opcodes.ALOAD, 0);
        addon.visitVarInsn(Opcodes.ALOAD, 1);
        addon.visitMethodInsn(Opcodes.INVOKESTATIC, "nc/handler/ScriptAddonHandler",
                "copyAddons", "(Ljava/io/File;Ljava/io/File;)V", false);
        addon.visitInsn(Opcodes.RETURN);
        addon.visitMaxs(0, 0);
        addon.visitEnd();

        MethodVisitor construct = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "construct", "()V", null, null);
        construct.visitCode();
        construct.visitInsn(Opcodes.ACONST_NULL);
        construct.visitInsn(Opcodes.ACONST_NULL);
        construct.visitMethodInsn(Opcodes.INVOKESTATIC, "org/apache/commons/io/FileUtils",
                "copyDirectory", "(Ljava/io/File;Ljava/io/File;)V", false);
        construct.visitInsn(Opcodes.ACONST_NULL);
        construct.visitMethodInsn(Opcodes.INVOKESTATIC, "org/apache/commons/io/FileUtils",
                "deleteDirectory", "(Ljava/io/File;)V", false);
        construct.visitInsn(Opcodes.RETURN);
        construct.visitMaxs(0, 0);
        construct.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    private static MethodNode findMethod(ClassNode node, String name, String descriptor) {
        for (Object objMethod : node.methods) {
            MethodNode method = (MethodNode) objMethod;
            if (name.equals(method.name) && descriptor.equals(method.desc)) return method;
        }
        throw new AssertionError("Missing transformed method " + name + descriptor);
    }

    private static void assertCall(MethodNode method, String owner, String name, int expected) {
        int actual = 0;
        for (AbstractInsnNode instruction = method.instructions.getFirst(); instruction != null;
             instruction = instruction.getNext()) {
            if (instruction instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) instruction;
                if (owner.equals(call.owner) && name.equals(call.name)) actual++;
            }
        }
        if (actual != expected) {
            throw new AssertionError(method.name + " expected " + expected + " calls to "
                    + owner + "." + name + ", got " + actual);
        }
    }
}
