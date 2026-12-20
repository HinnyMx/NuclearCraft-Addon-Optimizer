package com.ncoaddonoptimizer.cache;

import com.ncoaddonoptimizer.util.GameDirectory;
import com.ncoaddonoptimizer.util.OptimizerLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-copy cache used only while ScriptAddonHandler.copyAddons() is running.
 * A pass is reusable only if the full extracted .temp tree is unchanged.
 * Each individual copy is skipped only when its destination tree still
 * matches the post-copy content fingerprint saved by a previous successful pass.
 */
public final class AddonCopyCache {
    private static final int SCHEMA = 3;
    private static final String CACHE_FILE = "config/nco-addon-optimizer/addon-copy-cache.properties";
    private static final String SOURCE_ROOT = "resources/nuclearcraft/addons/.temp";
    private static final ThreadLocal<Pass> ACTIVE_PASS = new ThreadLocal<Pass>();
    private static final ThreadLocal<ConstructPass> ACTIVE_CONSTRUCT = new ThreadLocal<ConstructPass>();
    private static volatile String targetClassFingerprint = "unavailable";
    private static final AtomicLong GLOBAL_DELETE_MS = new AtomicLong(0);
    private static final AtomicLong GLOBAL_DELETE_COUNT = new AtomicLong(0);

    private AddonCopyCache() {
    }

    public static void setTargetClassFingerprint(String fingerprint) {
        if (fingerprint != null && fingerprint.matches("[0-9a-f]{64}")) {
            targetClassFingerprint = fingerprint;
        }
    }

    public static void beginPass() {
        Pass active = ACTIVE_PASS.get();
        if (active != null) {
            // copyAddons() recursively calls itself while walking addon trees.
            // Only the outermost invocation owns cache initialization/commit.
            active.depth++;
            OptimizerLog.info("Nested copyAddons invocation entered; depth=" + active.depth);
            return;
        }
        try {
            File gameDir = GameDirectory.get();
            File sourceRoot = new File(gameDir, SOURCE_ROOT);
            String sourceFingerprint = combinedFingerprint(TreeHasher.fingerprintContent(sourceRoot), targetClassFingerprint);
            Properties stored = loadCache();
            boolean reusable = SCHEMA == parseInt(stored.getProperty("schema"), -1)
                    && sourceFingerprint.equals(stored.getProperty("sourceFingerprint"));

            Map<String, String> entries = reusable ? readEntries(stored) : new LinkedHashMap<String, String>();
            Pass pass = new Pass(sourceRoot.getCanonicalFile(), sourceFingerprint, reusable, entries);
            ACTIVE_PASS.set(pass);
            OptimizerLog.info("copyAddons pass started: source=" + sourceFingerprint.substring(0, 12)
                    + ", cacheReusable=" + reusable + ", cachedPairs=" + entries.size());
        } catch (Exception failure) {
            ACTIVE_PASS.remove();
            OptimizerLog.warn("Cache disabled for this copyAddons pass; original copies will run. Reason: " + failure);
        }
    }

    public static void beginConstruct() {
        ConstructPass pass = ACTIVE_CONSTRUCT.get();
        if (pass != null) {
            pass.depth++;
            return;
        }
        ACTIVE_CONSTRUCT.set(new ConstructPass());
        OptimizerLog.info("construct pass started.");
    }

    public static void endConstruct() {
        ConstructPass pass = ACTIVE_CONSTRUCT.get();
        if (pass == null) {
            return;
        }
        if (pass.depth > 1) {
            pass.depth--;
            return;
        }
        ACTIVE_CONSTRUCT.remove();
        if (pass.failed) {
            OptimizerLog.warn("construct pass marked failed; cache not saved.");
            return;
        }
        try {
            File gameDir = GameDirectory.get();
            File ctDir = new File(gameDir, "resources/contenttweaker").getCanonicalFile();
            File ctBackup = new File(gameDir, "resources/.contenttweaker").getCanonicalFile();

            if (!ctDir.isDirectory() || ctBackup.exists()) {
                OptimizerLog.warn("ContentTweaker post-construct validation failed (backup exists or ctDir missing); cache not saved.");
                return;
            }

            File addonsRoot = new File(gameDir, "resources/nuclearcraft/addons").getCanonicalFile();
            String addonFp = TreeHasher.fingerprint(addonsRoot);
            String outputFp = TreeHasher.fingerprint(ctDir);

            Properties output = loadCache();
            output.setProperty("schema", String.valueOf(SCHEMA));
            output.setProperty("ct.targetClassFingerprint", targetClassFingerprint);
            output.setProperty("ct.addonFingerprint", addonFp);
            output.setProperty("ct.outputFingerprint", outputFp);
            saveCache(output);
            OptimizerLog.info("ContentTweaker lifecycle cache committed successfully.");
        } catch (Exception failure) {
            OptimizerLog.warn("Could not commit ContentTweaker lifecycle cache: " + failure);
        }
    }

    public static void abortConstruct() {
        ConstructPass pass = ACTIVE_CONSTRUCT.get();
        if (pass == null) {
            return;
        }
        pass.failed = true;
        pass.depth--;
        if (pass.depth <= 0) {
            ACTIVE_CONSTRUCT.remove();
            OptimizerLog.warn("construct pass aborted by exception.");
        }
    }

    public static void recordCopyMetric(long opId, String caller, int callSite, String source, String destination,
                                        String decision, String reason, boolean executed, long elapsedMs, boolean success, Throwable exception) {
        Pass pass = ACTIVE_PASS.get();
        if (pass != null) {
            pass.totalCopyCalls++;
            if (executed) {
                pass.totalOriginalCopyCalls++;
                pass.totalOriginalCopyMs += elapsedMs;
            }
        }
        OptimizerLog.info("Operation [copy]: opId=" + opId + ", caller=" + caller + ", callSite=" + callSite
                + ", sourcePath=" + source + ", destinationPath=" + destination
                + ", decision=" + decision + ", reason=" + reason + ", executed=" + executed
                + ", elapsedMs=" + elapsedMs + ", success=" + success);
    }

    public static void recordDeleteMetric(long opId, String caller, int callSite, String path,
                                          long elapsedMs, boolean success, Throwable exception) {
        GLOBAL_DELETE_COUNT.incrementAndGet();
        GLOBAL_DELETE_MS.addAndGet(elapsedMs);
        Pass pass = ACTIVE_PASS.get();
        if (pass != null) {
            pass.totalDeleteCalls++;
            pass.totalDeleteMs += elapsedMs;
        }
        OptimizerLog.info("Operation [delete]: opId=" + opId + ", caller=" + caller + ", callSite=" + callSite
                + ", path=" + path + ", elapsedMs=" + elapsedMs + ", success=" + success);
    }

    public static boolean shouldSkipContentTweakerLifecycle(File source, File destination) {
        if (isDisabled()) {
            return false;
        }
        try {
            File gameDir = GameDirectory.get();
            File src = source.getCanonicalFile();
            File dest = destination.getCanonicalFile();

            File ctDir = new File(gameDir, "resources/contenttweaker").getCanonicalFile();
            File ctBackup = new File(gameDir, "resources/.contenttweaker").getCanonicalFile();

            boolean isBackup = src.equals(ctDir) && dest.equals(ctBackup);
            boolean isRestore = src.equals(ctBackup) && dest.equals(ctDir);
            boolean isAddonCopy = dest.equals(ctDir) && isWithinAddons(gameDir, src);

            if (!isBackup && !isRestore && !isAddonCopy) {
                return false;
            }

            Properties stored = loadCompatibleCache();
            if (SCHEMA != parseInt(stored.getProperty("schema"), -1)) {
                return false;
            }
            if (!targetClassFingerprint.equals(stored.getProperty("ct.targetClassFingerprint"))) {
                return false;
            }

            File addonsRoot = new File(gameDir, "resources/nuclearcraft/addons").getCanonicalFile();
            String currentAddonFp = TreeHasher.fingerprint(addonsRoot);
            if (!currentAddonFp.equals(stored.getProperty("ct.addonFingerprint"))) {
                return false;
            }

            if (!ctDir.isDirectory()) {
                return false;
            }
            String currentOutputFp = TreeHasher.fingerprint(ctDir);
            if (!currentOutputFp.equals(stored.getProperty("ct.outputFingerprint"))) {
                return false;
            }

            if (ctBackup.exists()) {
                return false;
            }

            OptimizerLog.info("ContentTweaker lifecycle copy skipped [HIT]: " + src + " -> " + dest);
            return true;
        } catch (Exception failure) {
            OptimizerLog.warn("ContentTweaker lifecycle cache check failed; falling back to original copy: " + failure);
            return false;
        }
    }

    public static boolean shouldSkipContentTweakerRestore(File source, File destination) {
        return shouldSkipContentTweakerLifecycle(source, destination);
    }

    public static void recordSuccessfulContentTweakerRestore(File source, File destination) {
        // Handled by endConstruct()
    }

    private static boolean isWithinAddons(File gameDir, File file) throws IOException {
        File addonsRoot = new File(gameDir, "resources/nuclearcraft/addons").getCanonicalFile();
        Path parent = addonsRoot.toPath();
        Path child = file.getCanonicalFile().toPath();
        return child.startsWith(parent) && !child.equals(parent);
    }

    public static boolean shouldSkip(File source, File destination) {
        Pass pass = ACTIVE_PASS.get();
        if (pass == null || pass.failed || !pass.reusable || isDisabled()) {
            if (pass != null) {
                pass.misses++;
                OptimizerLog.info("Cache miss [pass not reusable or disabled]: destination=" + destination);
            }
            return false;
        }
        try {
            File canonicalSource = source.getCanonicalFile();
            File canonicalDestination = destination.getCanonicalFile();
            if (!isWithin(pass.sourceRoot, canonicalSource)) {
                return false;
            }
            String key = pairKey(canonicalSource, canonicalDestination);
            pass.destinations.put(key, canonicalDestination);
            String expectedDestination = pass.entries.get(key);
            if (expectedDestination == null) {
                pass.misses++;
                OptimizerLog.info("Cache miss [no entry]: source=" + canonicalSource + ", destination=" + canonicalDestination);
                return false;
            }
            if (!canonicalDestination.exists()) {
                pass.misses++;
                OptimizerLog.info("Cache miss [destination missing]: destination=" + canonicalDestination);
                return false;
            }
            String destinationPath = canonicalDestination.getPath();
            String actualDestination = pass.observedDestinationFingerprints.get(destinationPath);
            long startHash = System.currentTimeMillis();
            if (actualDestination == null) {
                actualDestination = TreeHasher.fingerprintContent(canonicalDestination);
                pass.observedDestinationFingerprints.put(destinationPath, actualDestination);
            }
            long hashMs = System.currentTimeMillis() - startHash;
            pass.totalHashMs += hashMs;

            if (expectedDestination.equals(actualDestination)) {
                pass.hits++;
                OptimizerLog.info("Cache hit: source=" + canonicalSource + ", destination=" + canonicalDestination + " (hashMs=" + hashMs + "ms)");
                return true;
            }
            pass.misses++;
            String expPrefix = expectedDestination.length() > 12 ? expectedDestination.substring(0, 12) : expectedDestination;
            String actPrefix = actualDestination.length() > 12 ? actualDestination.substring(0, 12) : actualDestination;
            OptimizerLog.info("Cache miss [destination content mismatch]: destination=" + canonicalDestination
                    + ", expectedPrefix=" + expPrefix + ", actualPrefix=" + actPrefix + " (hashMs=" + hashMs + "ms)");
            return false;
        } catch (Exception failure) {
            pass.misses++;
            OptimizerLog.warn("Cache validation failed; falling back to original copy: " + failure);
            return false;
        }
    }

    public static void recordSuccessfulCopy(File source, File destination) {
        recordSuccessfulCopy(source, destination, 0L);
    }

    public static void recordSuccessfulCopy(File source, File destination, long copyMs) {
        Pass pass = ACTIVE_PASS.get();
        if (pass == null || pass.failed || isDisabled()) {
            return;
        }
        try {
            File canonicalSource = source.getCanonicalFile();
            File canonicalDestination = destination.getCanonicalFile();
            pass.observedDestinationFingerprints.remove(canonicalDestination.getPath());
            if (!isWithin(pass.sourceRoot, canonicalSource)) {
                return;
            }
            String key = pairKey(canonicalSource, canonicalDestination);
            pass.destinations.put(key, canonicalDestination);
            long startHash = System.currentTimeMillis();
            String destinationFingerprint = TreeHasher.fingerprintContent(canonicalDestination);
            long hashMs = System.currentTimeMillis() - startHash;
            pass.totalHashMs += hashMs;
            pass.totalCopyMs += copyMs;
            pass.entries.put(key, destinationFingerprint);
            pass.recorded++;
            OptimizerLog.info("Recorded copy: source=" + canonicalSource + ", destination=" + canonicalDestination
                    + " (copyMs=" + copyMs + "ms, hashMs=" + hashMs + "ms)");
        } catch (Exception failure) {
            OptimizerLog.warn("Could not record copy result; this operation will be copied again next launch: " + failure);
        }
    }

    public static void endPass() {
        Pass pass = ACTIVE_PASS.get();
        if (pass == null) {
            return;
        }
        if (pass.depth > 1) {
            pass.depth--;
            OptimizerLog.info("Nested copyAddons invocation returned; depth=" + pass.depth);
            return;
        }
        pass.depth = 0;
        ACTIVE_PASS.remove();
        if (pass.failed) {
            OptimizerLog.warn("copyAddons pass was marked failed; cache changes were discarded.");
            return;
        }

        try {
            Properties output = loadCompatibleCache();
            if (isDisabled()) {
                OptimizerLog.info("Cache is disabled; pass results were not persisted.");
                return;
            }
            refreshDestinationFingerprints(pass);
            java.util.List<String> oldEntryKeys = new java.util.ArrayList<String>();
            for (String key : output.stringPropertyNames()) {
                if (key.startsWith("entry.") && key.endsWith(".destinationFingerprint")) {
                    oldEntryKeys.add(key);
                }
            }
            for (String key : oldEntryKeys) {
                output.remove(key);
            }
            output.setProperty("schema", String.valueOf(SCHEMA));
            output.setProperty("sourceFingerprint", pass.sourceFingerprint);
            output.setProperty("entryCount", String.valueOf(pass.entries.size()));
            for (Map.Entry<String, String> entry : pass.entries.entrySet()) {
                output.setProperty("entry." + entry.getKey() + ".destinationFingerprint", entry.getValue());
            }
            saveCache(output);
            long passDuration = System.currentTimeMillis() - pass.startTimeMs;
            OptimizerLog.info("copyAddons pass committed: hits=" + pass.hits
                    + ", misses=" + pass.misses + ", recorded=" + pass.recorded
                    + ", pairs=" + pass.entries.size()
                    + ", totalHashMs=" + pass.totalHashMs + "ms"
                    + ", totalCopyMs=" + pass.totalCopyMs + "ms"
                    + ", totalOriginalCopyMs=" + pass.totalOriginalCopyMs + "ms"
                    + ", totalDeleteMs=" + pass.totalDeleteMs + "ms"
                    + ", totalCopyCalls=" + pass.totalCopyCalls
                    + ", totalOriginalCopyCalls=" + pass.totalOriginalCopyCalls
                    + ", totalDeleteCalls=" + pass.totalDeleteCalls
                    + ", passDurationMs=" + passDuration + "ms");
        } catch (Exception failure) {
            OptimizerLog.warn("Could not commit cache; NCO processing completed normally: " + failure);
        }
    }

    public static void abortPass() {
        Pass pass = ACTIVE_PASS.get();
        if (pass == null) {
            return;
        }
        pass.failed = true;
        pass.depth--;
        if (pass.depth <= 0) {
            ACTIVE_PASS.remove();
            OptimizerLog.warn("copyAddons pass aborted by an escaping exception; cache was not committed.");
        } else {
            OptimizerLog.warn("Nested copyAddons invocation aborted; cache pass marked failed, depth=" + pass.depth);
        }
    }

    private static void refreshDestinationFingerprints(Pass pass) {
        Map<String, String> fingerprintsByPath = new LinkedHashMap<String, String>();
        for (Map.Entry<String, File> destinationEntry : pass.destinations.entrySet()) {
            String path = destinationEntry.getValue().getPath();
            String fingerprint = fingerprintsByPath.get(path);
            if (fingerprint == null) {
                try {
                    fingerprint = TreeHasher.fingerprintContent(destinationEntry.getValue());
                    fingerprintsByPath.put(path, fingerprint);
                } catch (Exception failure) {
                    pass.entries.remove(destinationEntry.getKey());
                    OptimizerLog.warn("Could not fingerprint final copy destination; it will not be cached: " + failure);
                    continue;
                }
            }
            pass.entries.put(destinationEntry.getKey(), fingerprint);
        }
    }

    private static boolean isDisabled() {
        if (Boolean.getBoolean("ncoaddonoptimizer.disableCache")) {
            return true;
        }
        return new File(GameDirectory.get(), "config/nco-addon-optimizer/disable-cache.txt").isFile();
    }

    private static Properties loadCache() {
        Properties properties = new Properties();
        File file = new File(GameDirectory.get(), CACHE_FILE);
        if (!file.isFile()) {
            return properties;
        }
        try (FileInputStream input = new FileInputStream(file)) {
            properties.load(input);
        } catch (Exception failure) {
            OptimizerLog.warn("Cache file is unreadable and will be rebuilt: " + failure);
            return new Properties();
        }
        return properties;
    }

    private static Properties loadCompatibleCache() {
        Properties properties = loadCache();
        if (SCHEMA != parseInt(properties.getProperty("schema"), -1)) {
            return new Properties();
        }
        return properties;
    }

    private static Map<String, String> readEntries(Properties properties) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        String prefix = "entry.";
        String suffix = ".destinationFingerprint";
        for (String name : properties.stringPropertyNames()) {
            if (name.startsWith(prefix) && name.endsWith(suffix)) {
                String key = name.substring(prefix.length(), name.length() - suffix.length());
                String value = properties.getProperty(name);
                if (key.matches("[0-9a-f]{64}") && value != null && value.matches("[0-9a-f]{64}")) {
                    result.put(key, value);
                }
            }
        }
        return result;
    }

    private static void saveCache(Properties properties) throws IOException {
        File file = new File(GameDirectory.get(), CACHE_FILE);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Cannot create cache directory: " + parent);
        }
        File temporary = new File(parent, file.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            properties.store(output, "NCOAddonOptimizer cache; delete this file to invalidate");
            output.getFD().sync();
        }
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String combinedFingerprint(String sourceFingerprint, String classFingerprint) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(sourceFingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(classFingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return TreeHasher.hex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String pairKey(File source, File destination) {
        String value = source.getPath() + "\u0000" + destination.getPath();
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return TreeHasher.hex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean isWithin(File parent, File child) throws IOException {
        Path parentPath = parent.getCanonicalFile().toPath();
        Path childPath = child.getCanonicalFile().toPath();
        return childPath.startsWith(parentPath) && !childPath.equals(parentPath);
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static final class Pass {
        private final File sourceRoot;
        private final String sourceFingerprint;
        private final boolean reusable;
        private final Map<String, String> entries;
        private final Map<String, File> destinations = new LinkedHashMap<String, File>();
        private final Map<String, String> observedDestinationFingerprints = new LinkedHashMap<String, String>();
        private final long startTimeMs = System.currentTimeMillis();
        private int hits;
        private int misses;
        private int recorded;
        private int depth = 1;
        private boolean failed;
        private long totalHashMs;
        private long totalCopyMs;
        private long totalOriginalCopyMs;
        private long totalDeleteMs;
        private int totalCopyCalls;
        private int totalOriginalCopyCalls;
        private int totalDeleteCalls;

        private Pass(File sourceRoot, String sourceFingerprint, boolean reusable, Map<String, String> entries) {
            this.sourceRoot = sourceRoot;
            this.sourceFingerprint = sourceFingerprint;
            this.reusable = reusable;
            this.entries = entries;
        }
    }

    private static final class ConstructPass {
        private int depth = 1;
        private boolean failed;
    }
}
