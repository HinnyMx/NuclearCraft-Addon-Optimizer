package com.ncoaddonoptimizer.transform;

import com.ncoaddonoptimizer.util.OptimizerLog;
import com.ncoaddonoptimizer.cache.AddonCopyCache;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;

/**
 * Rewrites FileUtils.copyDirectory(File, File) and FileUtils.deleteDirectory(File)
 * call sites inside NCO's addon-copy methods and construct(), and injects
 * lifecycle hooks for construct().
 */
public final class NCOAddonTransformer implements IClassTransformer {

    private static final String TARGET_CLASS = "nc/handler/ScriptAddonHandler";
    private static final String FILE_UTILS = "org/apache/commons/io/FileUtils";
    private static final String FILE_DESC = "(Ljava/io/File;Ljava/io/File;)V";
    private static final String BRIDGE = "com/ncoaddonoptimizer/hooks/CopyDirectoryBridge";
    private static final String BRIDGE_METHOD = "copyDirectory";
    private static final String DELETE_DESC = "(Ljava/io/File;)V";
    private static final String DELETE_BRIDGE = "com/ncoaddonoptimizer/hooks/DeleteDirectoryBridge";
    private static final String DELETE_METHOD = "deleteDirectory";
    private static final String CACHE = "com/ncoaddonoptimizer/cache/AddonCopyCache";

    private static volatile boolean transformReported;

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null || !isTarget(name, transformedName)) {
            return basicClass;
        }

        try {
            AddonClassFingerprint.capture(basicClass);
            ClassReader reader = new ClassReader(basicClass);
            ClassNode node = new ClassNode(Opcodes.ASM5);
            reader.accept(node, 0);

            int addonMethods = 0;
            int addonReplacements = 0;
            int constructReplacements = 0;
            int constructDeleteReplacements = 0;
            int unsupportedCalls = 0;

            for (Object objMethod : node.methods) {
                MethodNode method = (MethodNode) objMethod;
                boolean isAddonPass = "copyAddons".equals(method.name) && method.desc.endsWith(")V");
                boolean isConstruct = "construct".equals(method.name) && method.desc.endsWith(")V");
                if (!isAddonPass && !isConstruct) {
                    continue;
                }

                int methodReplacements = 0;
                for (ListIterator<AbstractInsnNode> it = method.instructions.iterator(); it.hasNext();) {
                    AbstractInsnNode instruction = it.next();
                    if (!(instruction instanceof MethodInsnNode)) {
                        continue;
                    }

                    MethodInsnNode call = (MethodInsnNode) instruction;
                    if (call.getOpcode() != Opcodes.INVOKESTATIC
                            || !FILE_UTILS.equals(call.owner)) {
                        continue;
                    }

                    if ("copyDirectory".equals(call.name) && FILE_DESC.equals(call.desc)) {
                        method.instructions.set(call, new MethodInsnNode(
                                Opcodes.INVOKESTATIC, BRIDGE, BRIDGE_METHOD, FILE_DESC, false));
                        methodReplacements++;
                        if (isAddonPass) {
                            addonReplacements++;
                        } else {
                            constructReplacements++;
                        }
                    } else if ("deleteDirectory".equals(call.name) && DELETE_DESC.equals(call.desc)) {
                        method.instructions.set(call, new MethodInsnNode(
                                Opcodes.INVOKESTATIC, DELETE_BRIDGE, DELETE_METHOD, DELETE_DESC, false));
                        methodReplacements++;
                        constructDeleteReplacements++;
                    } else {
                        unsupportedCalls++;
                        OptimizerLog.warn("Unsupported FileUtils overload in "
                                + method.name + method.desc + ": " + call.name + call.desc);
                    }
                }

                if (isAddonPass && methodReplacements > 0) {
                    if (injectPassHooks(method)) {
                        addonMethods++;
                    } else {
                        OptimizerLog.warn("copyAddons() did not match the expected void-returning shape.");
                    }
                }

                if (isConstruct) {
                    if (injectConstructHooks(method)) {
                        OptimizerLog.info("Injected construct lifecycle hooks.");
                    } else {
                        OptimizerLog.warn("construct() did not match the expected void-returning shape.");
                    }
                }
            }

            if (addonReplacements == 0 && constructReplacements == 0 && constructDeleteReplacements == 0) {
                OptimizerLog.warn("ScriptAddonHandler was found, but no supported copyDirectory or deleteDirectory call was found. No bytecode changes applied.");
                return basicClass;
            }

            ClassWriter writer = new SafeFrameClassWriter(reader,
                    ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            if (!transformReported) {
                transformReported = true;
                OptimizerLog.info("Transformed ScriptAddonHandler: copyAddons methods=" + addonMethods
                        + ", addon copy calls=" + addonReplacements
                        + ", construct copy calls=" + constructReplacements
                        + ", construct delete calls=" + constructDeleteReplacements
                        + ", unsupported overloads=" + unsupportedCalls);
            }
            return writer.toByteArray();
        } catch (Throwable failure) {
            OptimizerLog.error("Failed to transform ScriptAddonHandler; original bytecode will be used", failure);
            return basicClass;
        }
    }

    private static final class SafeFrameClassWriter extends ClassWriter {
        private SafeFrameClassWriter(ClassReader reader, int flags) {
            super(reader, flags);
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            ClassLoader own = NCOAddonTransformer.class.getClassLoader();
            try {
                Class<?> first = load(type1, context, own);
                Class<?> second = load(type2, context, own);
                if (first.isAssignableFrom(second)) return type1;
                if (second.isAssignableFrom(first)) return type2;
                if (first.isInterface() || second.isInterface()) return "java/lang/Object";
                do {
                    first = first.getSuperclass();
                } while (first != null && !first.isAssignableFrom(second));
                return first == null ? "java/lang/Object" : first.getName().replace('.', '/');
            } catch (Throwable unavailableDuringTransform) {
                throw new IllegalStateException("Cannot safely compute common superclass for "
                        + type1 + " and " + type2, unavailableDuringTransform);
            }
        }

        private static Class<?> load(String internalName, ClassLoader first, ClassLoader second)
                throws ClassNotFoundException {
            String binaryName = internalName.replace('/', '.');
            if (first != null) {
                try {
                    return Class.forName(binaryName, false, first);
                } catch (ClassNotFoundException ignored) {
                }
            }
            return Class.forName(binaryName, false, second);
        }
    }

    private static final class AddonClassFingerprint {
        private static void capture(byte[] bytes) throws Exception {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            AddonCopyCache.setTargetClassFingerprint(com.ncoaddonoptimizer.cache.TreeHasher.hex(digest.digest(bytes)));
        }
    }

    private static boolean isTarget(String name, String transformedName) {
        return TARGET_CLASS.equals(name)
                || TARGET_CLASS.equals(transformedName)
                || "nc.handler.ScriptAddonHandler".equals(name)
                || "nc.handler.ScriptAddonHandler".equals(transformedName);
    }

    private static boolean injectPassHooks(MethodNode method) {
        List<AbstractInsnNode> returns = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode instruction = method.instructions.getFirst(); instruction != null;
             instruction = instruction.getNext()) {
            int opcode = instruction.getOpcode();
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                if (opcode != Opcodes.RETURN) {
                    return false;
                }
                returns.add(instruction);
            }
        }
        if (returns.isEmpty()) {
            return false;
        }

        LabelNode tryStart = new LabelNode();
        LabelNode tryEnd = new LabelNode();
        LabelNode normalExit = new LabelNode();
        LabelNode exceptionExit = new LabelNode();

        InsnList entry = new InsnList();
        entry.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "beginPass", "()V", false));
        entry.add(tryStart);
        method.instructions.insertBefore(method.instructions.getFirst(), entry);

        for (AbstractInsnNode returnInstruction : returns) {
            method.instructions.set(returnInstruction, new JumpInsnNode(Opcodes.GOTO, normalExit));
        }

        InsnList exits = new InsnList();
        exits.add(tryEnd);
        exits.add(normalExit);
        exits.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "endPass", "()V", false));
        exits.add(new org.objectweb.asm.tree.InsnNode(Opcodes.RETURN));
        exits.add(exceptionExit);
        exits.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "abortPass", "()V", false));
        exits.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ATHROW));
        method.instructions.add(exits);
        method.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, exceptionExit, "java/lang/Throwable"));
        return true;
    }

    private static boolean injectConstructHooks(MethodNode method) {
        List<AbstractInsnNode> returns = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode instruction = method.instructions.getFirst(); instruction != null;
             instruction = instruction.getNext()) {
            int opcode = instruction.getOpcode();
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                if (opcode != Opcodes.RETURN) {
                    return false;
                }
                returns.add(instruction);
            }
        }
        if (returns.isEmpty()) {
            return false;
        }

        LabelNode tryStart = new LabelNode();
        LabelNode tryEnd = new LabelNode();
        LabelNode normalExit = new LabelNode();
        LabelNode exceptionExit = new LabelNode();

        InsnList entry = new InsnList();
        entry.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "beginConstruct", "()V", false));
        entry.add(tryStart);
        method.instructions.insertBefore(method.instructions.getFirst(), entry);

        for (AbstractInsnNode returnInstruction : returns) {
            method.instructions.set(returnInstruction, new JumpInsnNode(Opcodes.GOTO, normalExit));
        }

        InsnList exits = new InsnList();
        exits.add(tryEnd);
        exits.add(normalExit);
        exits.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "endConstruct", "()V", false));
        exits.add(new org.objectweb.asm.tree.InsnNode(Opcodes.RETURN));
        exits.add(exceptionExit);
        exits.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CACHE, "abortConstruct", "()V", false));
        exits.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ATHROW));
        method.instructions.add(exits);
        method.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, exceptionExit, "java/lang/Throwable"));
        return true;
    }
}
