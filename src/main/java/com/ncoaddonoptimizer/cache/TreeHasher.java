package com.ncoaddonoptimizer.cache;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Deterministic SHA-256 fingerprint for a file/directory tree.
 * Names and file bytes are always included. File modification times are
 * optional because freshly extracted ZIP entries can receive new timestamps
 * despite containing identical data. Symlinks are rejected.
 */
public final class TreeHasher {
    private static final int BUFFER_SIZE = 64 * 1024;

    private TreeHasher() {
    }

    public static String fingerprint(File root) throws IOException {
        return fingerprint(root.toPath(), true);
    }

    public static String fingerprintContent(File root) throws IOException {
        return fingerprint(root.toPath(), false);
    }

    public static String fingerprintContent(Path root) throws IOException {
        return fingerprint(root, false);
    }

    public static String fingerprint(Path root) throws IOException {
        return fingerprint(root, true);
    }

    public static String fingerprint(Path root, boolean includeFileTimestamps) throws IOException {
        MessageDigest digest = sha256();
        if (!Files.exists(root)) {
            update(digest, "MISSING\u0000");
            update(digest, root.toAbsolutePath().normalize().toString());
            return hex(digest.digest());
        }
        Path absoluteRoot = root.toAbsolutePath().normalize();
        update(digest, "ROOT\u0000");
        update(digest, absoluteRoot.toString());
        visit(absoluteRoot, absoluteRoot, digest, includeFileTimestamps);
        return hex(digest.digest());
    }

    private static void visit(Path root, Path current, MessageDigest digest, boolean includeFileTimestamps) throws IOException {
        if (Files.isSymbolicLink(current)) {
            throw new IOException("Symbolic links are not fingerprinted: " + current);
        }

        BasicFileAttributes attributes = Files.readAttributes(current, BasicFileAttributes.class);
        String relative = root.equals(current) ? "." : root.relativize(current).toString().replace(File.separatorChar, '/');
        update(digest, attributes.isDirectory() ? "DIR\u0000" : "FILE\u0000");
        update(digest, relative);
        // File timestamps are preserved by Commons IO copyDirectory and are
        // therefore part of the copied-file state. Directory timestamps are
        // excluded because extraction can update them independently of content.
        long length = attributes.isRegularFile() ? attributes.size() : -1L;
        long modified = attributes.isRegularFile() && includeFileTimestamps
                ? attributes.lastModifiedTime().toMillis() : -1L;
        update(digest, "\u0000" + length + "\u0000" + modified + "\u0000");

        if (attributes.isDirectory()) {
            File[] children = current.toFile().listFiles();
            if (children == null) {
                throw new IOException("Cannot list directory: " + current);
            }
            Arrays.sort(children, new Comparator<File>() {
                @Override
                public int compare(File left, File right) {
                    return left.getName().compareTo(right.getName());
                }
            });
            for (File child : children) {
                if (child.getName().equals(".temp")) {
                    continue;
                }
                visit(root, child.toPath(), digest, includeFileTimestamps);
            }
        } else if (attributes.isRegularFile()) {
            updateFileBytes(current.toFile(), digest);
        } else {
            throw new IOException("Unsupported filesystem entry: " + current);
        }
    }

    private static void updateFileBytes(File file, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file), BUFFER_SIZE)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }

    private static void update(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    public static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 0x0F, 16));
            result.append(Character.forDigit(value & 0x0F, 16));
        }
        return result.toString();
    }
}
