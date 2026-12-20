package com.ncoaddonoptimizer.hooks;

import com.ncoaddonoptimizer.cache.AddonCopyCache;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Replacement for Commons IO FileUtils.deleteDirectory(File) invocation sites
 * inside NCO's script addon handler. Measures delete execution time and metrics.
 */
public final class DeleteDirectoryBridge {
    private static volatile Method originalDeleteDirectory;
    private static final AtomicLong OPERATION_COUNTER = new AtomicLong(1);

    private DeleteDirectoryBridge() {
    }

    public static void deleteDirectory(File directory) throws IOException {
        long opId = OPERATION_COUNTER.getAndIncrement();
        String path = directory != null ? directory.getAbsolutePath() : "null";
        StackTraceElement callerElement = getCallerElement();
        String caller = callerElement != null ? callerElement.getMethodName() : "unknown";
        int callSite = callerElement != null ? callerElement.getLineNumber() : -1;

        long startNano = System.nanoTime();
        boolean success = false;
        Throwable thrown = null;
        try {
            invokeOriginal(directory);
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
            throw new IOException("Commons IO deleteDirectory failed", t);
        } finally {
            long elapsedNs = System.nanoTime() - startNano;
            long elapsedMs = elapsedNs / 1_000_000L;
            AddonCopyCache.recordDeleteMetric(opId, caller, callSite, path, elapsedMs, success, thrown);
        }
    }

    private static void invokeOriginal(File directory) throws IOException {
        try {
            Method method = getOriginalMethod();
            method.invoke(null, directory);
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
            throw new IOException("Commons IO deleteDirectory failed", cause);
        } catch (ReflectiveOperationException failure) {
            throw new IOException("Could not invoke the original Commons IO deleteDirectory(File)", failure);
        }
    }

    private static Method getOriginalMethod() throws ReflectiveOperationException {
        Method method = originalDeleteDirectory;
        if (method != null) {
            return method;
        }
        synchronized (DeleteDirectoryBridge.class) {
            method = originalDeleteDirectory;
            if (method == null) {
                ClassLoader context = Thread.currentThread().getContextClassLoader();
                Class<?> fileUtils;
                try {
                    fileUtils = Class.forName("org.apache.commons.io.FileUtils", true, context);
                } catch (ClassNotFoundException firstFailure) {
                    fileUtils = Class.forName("org.apache.commons.io.FileUtils", true,
                            DeleteDirectoryBridge.class.getClassLoader());
                }
                method = fileUtils.getMethod("deleteDirectory", File.class);
                originalDeleteDirectory = method;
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
