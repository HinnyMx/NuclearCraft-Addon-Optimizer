package com.ncoaddonoptimizer.util;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

/** Small logger that does not depend on Log4j during early coremod loading. */
public final class OptimizerLog {
    private static final Object LOCK = new Object();
    private static final SimpleDateFormat FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");

    private OptimizerLog() {
    }

    public static void info(String message) {
        write("INFO", message, null);
    }

    public static void warn(String message) {
        write("WARN", message, null);
    }

    public static void error(String message, Throwable failure) {
        write("ERROR", message, failure);
    }

    private static void write(String level, String message, Throwable failure) {
        String line;
        synchronized (FORMAT) {
            line = "[" + FORMAT.format(new Date()) + "] [" + level + "] " + message;
        }
        System.out.println("[NCOAddonOptimizer] " + line);

        synchronized (LOCK) {
            File logFile = new File(GameDirectory.get(), "logs/nco-addon-optimizer.log");
            File parent = logFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                return;
            }
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(logFile, true), StandardCharsets.UTF_8))) {
                writer.write(line);
                writer.newLine();
                if (failure != null) {
                    writer.write(failure.toString());
                    writer.newLine();
                    for (StackTraceElement element : failure.getStackTrace()) {
                        writer.write("    at ");
                        writer.write(element.toString());
                        writer.newLine();
                    }
                }
            } catch (IOException ignored) {
                // Logging must never prevent the original NCO file operation.
            }
        }
    }
}
