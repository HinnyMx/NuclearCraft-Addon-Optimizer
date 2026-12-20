package com.ncoaddonoptimizer.hooks;

import com.ncoaddonoptimizer.cache.AddonCopyCache;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Replacement for the exact Commons IO FileUtils.copyDirectory(File, File)
 * invocation sites found inside NCO's copyAddons() method.
 * The original Commons IO implementation is invoked reflectively on misses.
 */
public final class CopyDirectoryBridge {
    private static volatile Method originalCopyDirectory;
    private static final AtomicLong OPERATION_COUNTER = new AtomicLong(1);

    private CopyDirectoryBridge() {
    }

    public static void copyDirectory(File source, File destination) throws IOException {
        long opId = OPERATION_COUNTER.getAndIncrement();
        String sourcePath = source != null ? source.getAbsolutePath() : "null";
        String destPath = destination != null ? destination.getAbsolutePath() : "null";
        StackTraceElement callerElement = getCallerElement();
        String caller = callerElement != null ? callerElement.getMethodName() : "unknown";
        int callSite = callerElement != null ? callerElement.getLineNumber() : -1;

        if (AddonCopyCache.shouldSkipContentTweakerLifecycle(source, destination)) {
            AddonCopyCache.recordCopyMetric(opId, caller, callSite, sourcePath, destPath, "HIT", "ContentTweaker lifecycle hit", false, 0L, true, null);
            return;
        }

        boolean skipped = AddonCopyCache.shouldSkip(source, destination);
        if (skipped) {
            AddonCopyCache.recordCopyMetric(opId, caller, callSite, sourcePath, destPath, "HIT", "Cache hit", false, 0L, true, null);
            return;
        }

        long startNano = System.nanoTime();
        boolean success = false;
        Throwable thrown = null;
        try {
            invokeOriginal(source, destination);
            success = true;
        } catch (Throwable t) {
            thrown = t;
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            if (t instanceof Error) {
                throw (Error) t;
            }
            throw new IOException("Commons IO copyDirectory failed", t);
        } finally {
            long elapsedNs = System.nanoTime() - startNano;
            long elapsedMs = elapsedNs / 1_000_000L;
            AddonCopyCache.recordCopyMetric(opId, caller, callSite, sourcePath, destPath, "MISS", "Cache miss or executed copy", true, elapsedMs, success, thrown);
            if (success) {
                AddonCopyCache.recordSuccessfulCopy(source, destination, elapsedMs);
            }
        }
    }

    private static void invokeOriginal(File source, File destination) throws IOException {
        try {
            Method method = getOriginalMethod();
            method.invoke(null, source, destination);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IOException("Commons IO copyDirectory failed", cause);
        } catch (ReflectiveOperationException failure) {
            throw new IOException("Could not invoke the original Commons IO copyDirectory(File, File)", failure);
        }
    }

    private static Method getOriginalMethod() throws ReflectiveOperationException {
        Method method = originalCopyDirectory;
        if (method != null) {
            return method;
        }
        synchronized (CopyDirectoryBridge.class) {
            method = originalCopyDirectory;
            if (method == null) {
                ClassLoader context = Thread.currentThread().getContextClassLoader();
                Class<?> fileUtils;
                try {
                    fileUtils = Class.forName("org.apache.commons.io.FileUtils", true, context);
                } catch (ClassNotFoundException firstFailure) {
                    fileUtils = Class.forName("org.apache.commons.io.FileUtils", true,
                            CopyDirectoryBridge.class.getClassLoader());
                }
                method = fileUtils.getMethod("copyDirectory", File.class, File.class);
                originalCopyDirectory = method;
            }
        }
        return method;
    }

    private static StackTraceElement getCallerElement() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        for (int i = 0; i < stack.length; i++) {
            if (stack[i].getClassName().equals("nc.handler.ScriptAddonHandler")) {
                return stack[i];
            }
        }
        return stack.length > 3 ? stack[3] : null;
    }
}
