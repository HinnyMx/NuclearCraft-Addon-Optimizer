package com.ncoaddonoptimizer.util;

import java.io.File;

/** Resolves the Minecraft instance directory supplied by Forge. */
public final class GameDirectory {
    private static volatile File gameDirectory;

    private GameDirectory() {
    }

    public static void set(File directory) {
        if (directory != null) {
            gameDirectory = directory.getAbsoluteFile();
        }
    }

    public static File get() {
        File configured = gameDirectory;
        if (configured != null) {
            return configured;
        }
        return new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
    }
}
