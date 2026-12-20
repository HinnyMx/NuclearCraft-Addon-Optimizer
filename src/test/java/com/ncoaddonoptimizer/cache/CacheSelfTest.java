package com.ncoaddonoptimizer.cache;

import com.ncoaddonoptimizer.util.GameDirectory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Properties;

/** Runnable smoke tests; no JUnit dependency is required. */
public final class CacheSelfTest {
    private CacheSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path temporary = Files.createTempDirectory("nco-addon-optimizer-test");
        try {
            testContentFingerprintOperations(temporary.resolve("fingerprint"));
            testCacheHitAndInvalidation(temporary.resolve("instance"));
            testContentTweakerRestoreCache(temporary.resolve("contenttweaker-instance"));
            testRecursivePassLifecycle(temporary.resolve("recursive-instance"));
            testOldSchemaRejection(temporary.resolve("schema-instance"));
            System.out.println("NCOAddonOptimizer self-test: PASS");
        } finally {
            deleteRecursively(temporary);
        }
    }

    private static void testContentFingerprintOperations(Path root) throws Exception {
        Files.createDirectories(root);
        Path first = root.resolve("nested/one.txt");
        Files.createDirectories(first.getParent());
        Files.write(first, "alpha".getBytes(StandardCharsets.UTF_8));

        // 1. Identical tree contents with different file modification times produce the same destination content fingerprint.
        String original = TreeHasher.fingerprintContent(root);
        assertEquals(original, TreeHasher.fingerprintContent(root), "stable fingerprint");
        Files.setLastModifiedTime(first, java.nio.file.attribute.FileTime.fromMillis(
                Files.getLastModifiedTime(first).toMillis() - 10000L));
        assertEquals(original, TreeHasher.fingerprintContent(root),
                "content fingerprint must ignore modification time changes");

        // 2. Modifying file contents changes the fingerprint.
        Files.write(first, "beta".getBytes(StandardCharsets.UTF_8));
        String modifiedContent = TreeHasher.fingerprintContent(root);
        assertNotEquals(original, modifiedContent, "modifying file contents must change fingerprint");

        // 3. Adding a file changes the fingerprint.
        Path added = root.resolve("nested/added.txt");
        Files.write(added, "new".getBytes(StandardCharsets.UTF_8));
        String addedFile = TreeHasher.fingerprintContent(root);
        assertNotEquals(modifiedContent, addedFile, "adding a file must change fingerprint");

        // 4. Removing a file changes the fingerprint.
        Files.delete(added);
        String removedFile = TreeHasher.fingerprintContent(root);
        assertEquals(modifiedContent, removedFile, "removing file must return fingerprint to modified state");

        // 5. Renaming/moving a file changes the fingerprint.
        Path moved = root.resolve("moved_one.txt");
        Files.move(first, moved);
        String renamedFile = TreeHasher.fingerprintContent(root);
        assertNotEquals(modifiedContent, renamedFile, "renaming/moving a file must change fingerprint");

        // 6. Empty-directory behavior is deterministic and consistent.
        Path emptyDir = root.resolve("empty_dir");
        Files.createDirectories(emptyDir);
        String withEmptyDir = TreeHasher.fingerprintContent(root);
        assertEquals(withEmptyDir, TreeHasher.fingerprintContent(root), "empty directory fingerprint must be deterministic");
    }

    private static void testOldSchemaRejection(Path gameDir) throws Exception {
        GameDirectory.set(gameDir.toFile());
        Path cacheFile = gameDir.resolve("config/nco-addon-optimizer/addon-copy-cache.properties");
        Files.createDirectories(cacheFile.getParent());
        Properties oldProps = new Properties();
        oldProps.setProperty("schema", "1");
        oldProps.setProperty("sourceFingerprint", "dummy");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(cacheFile.toFile())) {
            oldProps.store(out, "Old schema cache");
        }

        AddonCopyCache.beginPass();
        AddonCopyCache.endPass();
    }

    private static void testCacheHitAndInvalidation(Path gameDir) throws Exception {
        Path sourceRoot = gameDir.resolve("resources/nuclearcraft/addons/.temp/addon/models");
        Path sourceFile = sourceRoot.resolve("sample.json");
        Files.createDirectories(sourceRoot);
        Files.write(sourceFile, "{\"model\":1}".getBytes(StandardCharsets.UTF_8));

        Path destination = gameDir.resolve("resources/nuclearcraft/models/addon");
        Files.createDirectories(destination);
        Files.write(destination.resolve("sample.json"), "{\"model\":1}".getBytes(StandardCharsets.UTF_8));

        GameDirectory.set(gameDir.toFile());
        AddonCopyCache.beginPass();
        assertFalse(AddonCopyCache.shouldSkip(sourceRoot.toFile(), destination.toFile()),
                "first pass must miss without a cache entry");
        AddonCopyCache.recordSuccessfulCopy(sourceRoot.toFile(), destination.toFile());
        AddonCopyCache.endPass();

        // Simulate a timestamp rewrite without changing bytes.
        Files.setLastModifiedTime(sourceFile, java.nio.file.attribute.FileTime.fromMillis(
                Files.getLastModifiedTime(sourceFile).toMillis() + 5000L));
        AddonCopyCache.beginPass();
        assertTrue(AddonCopyCache.shouldSkip(sourceRoot.toFile(), destination.toFile()),
                "unchanged source/destination content should hit despite timestamp changes");
        AddonCopyCache.endPass();

        Files.write(sourceFile, "{\"model\":2}".getBytes(StandardCharsets.UTF_8));
        AddonCopyCache.beginPass();
        assertFalse(AddonCopyCache.shouldSkip(sourceRoot.toFile(), destination.toFile()),
                "source change must invalidate the whole pass");
        Files.write(destination.resolve("sample.json"), "{\"model\":2}".getBytes(StandardCharsets.UTF_8));
        AddonCopyCache.recordSuccessfulCopy(sourceRoot.toFile(), destination.toFile());
        AddonCopyCache.endPass();

        // Tampering with output must force a copy.
        Files.write(destination.resolve("sample.json"), "tampered".getBytes(StandardCharsets.UTF_8));
        AddonCopyCache.beginPass();
        assertFalse(AddonCopyCache.shouldSkip(sourceRoot.toFile(), destination.toFile()),
                "output mismatch must force a copy");
        Files.write(destination.resolve("sample.json"), "{\"model\":2}".getBytes(StandardCharsets.UTF_8));
        AddonCopyCache.recordSuccessfulCopy(sourceRoot.toFile(), destination.toFile());
        AddonCopyCache.endPass();
    }

    private static void testRecursivePassLifecycle(Path gameDir) throws Exception {
        Path source = gameDir.resolve("resources/nuclearcraft/addons/.temp/addon/assets");
        Path destination = gameDir.resolve("resources/nuclearcraft/assets/addon");
        Files.createDirectories(source);
        Files.createDirectories(destination);
        Files.write(source.resolve("asset.txt"), "stable".getBytes(StandardCharsets.UTF_8));
        Files.write(destination.resolve("asset.txt"), "stable".getBytes(StandardCharsets.UTF_8));
        GameDirectory.set(gameDir.toFile());

        AddonCopyCache.beginPass();
        AddonCopyCache.recordSuccessfulCopy(source.toFile(), destination.toFile());
        AddonCopyCache.beginPass(); // recursive copyAddons() entry
        AddonCopyCache.endPass();   // recursive return must not commit yet
        Path cacheFile = gameDir.resolve("config/nco-addon-optimizer/addon-copy-cache.properties");
        assertFalse(Files.exists(cacheFile), "nested return must not commit the pass");
        AddonCopyCache.endPass();   // outermost return commits
        assertTrue(Files.isRegularFile(cacheFile), "outermost return must commit the pass");
        byte[] committed = Files.readAllBytes(cacheFile);

        AddonCopyCache.beginPass();
        AddonCopyCache.beginPass(); // nested invocation
        AddonCopyCache.abortPass(); // exception escaped the nested frame
        AddonCopyCache.endPass();   // parent caught it and returned normally
        assertArrayEquals(committed, Files.readAllBytes(cacheFile),
                "failed recursive pass must not overwrite the prior valid cache");
    }

    private static void testContentTweakerRestoreCache(Path gameDir) throws Exception {
        Path source = gameDir.resolve("resources/.contenttweaker");
        Path destination = gameDir.resolve("resources/contenttweaker");
        Files.createDirectories(source);
        Files.createDirectories(destination);
        Files.write(source.resolve("script.zs"), "val x = 1".getBytes(StandardCharsets.UTF_8));
        Files.write(destination.resolve("script.zs"), "val x = 1".getBytes(StandardCharsets.UTF_8));

        Path addonsRoot = gameDir.resolve("resources/nuclearcraft/addons");
        Files.createDirectories(addonsRoot);
        Files.write(addonsRoot.resolve("addon.txt"), "addon".getBytes(StandardCharsets.UTF_8));

        GameDirectory.set(gameDir.toFile());
        AddonCopyCache.setTargetClassFingerprint("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");

        AddonCopyCache.beginConstruct();
        deleteRecursively(source);
        AddonCopyCache.endConstruct();

        assertTrue(AddonCopyCache.shouldSkipContentTweakerLifecycle(destination.toFile(), source.toFile()),
                "unchanged ContentTweaker lifecycle skip should hit for backup");
        assertTrue(AddonCopyCache.shouldSkipContentTweakerLifecycle(addonsRoot.resolve("addon.txt").toFile(), destination.toFile()),
                "unchanged ContentTweaker lifecycle skip should hit for addon copy");
        assertTrue(AddonCopyCache.shouldSkipContentTweakerLifecycle(source.toFile(), destination.toFile()),
                "unchanged ContentTweaker lifecycle skip should hit for restore");

        Files.write(destination.resolve("script.zs"), "user edit".getBytes(StandardCharsets.UTF_8));
        assertFalse(AddonCopyCache.shouldSkipContentTweakerLifecycle(source.toFile(), destination.toFile()),
                "modified ContentTweaker destination must invalidate");
    }

    private static void assertTrue(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void assertFalse(boolean value, String message) {
        if (value) throw new AssertionError(message);
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual, String message) {
        if (!java.util.Arrays.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    private static void assertNotEquals(Object left, Object right, String message) {
        if (left == null ? right == null : left.equals(right)) {
            throw new AssertionError(message + ": both=" + left);
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException failure) {
                    throw new RuntimeException(failure);
                }
            });
        }
    }
}
