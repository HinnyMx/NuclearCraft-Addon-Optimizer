# Technical Specification

## Coremod Registration & Transformation
- **Coremod Class:** `com.ncoaddonoptimizer.core.OptimizerCorePlugin`
- **FMLLoadingPlugin Implementation:** Registers `com.ncoaddonoptimizer.transform.NCOAddonTransformer` to transform target classes during class loading before bytecode verification.
- **Transformer Scope:** Targets `nc.handler.ScriptAddonHandler`. It intercepts static method calls matching descriptor `org/apache/commons/io/FileUtils.copyDirectory(File, File)` inside void-returning `copyAddons` overloads and `construct` methods, redirecting them to `CopyDirectoryBridge.copyDirectory(File, File)`.
- **Frame Computation:** Enables ASM COMPUTE_FRAMES because a catch-all exception handler is injected to guarantee safe cleanup on errors.

## Cache Lifecycle & Fingerprinting
- **Input Source Tree:** `resources/nuclearcraft/addons/.temp`.
- **Source Fingerprint:** Computed via `TreeHasher` using relative paths, file sizes, and content hashes. Timestamps are ignored to accommodate extraction variations.
- **Class Integrity:** The untransformed bytecode hash of `ScriptAddonHandler` is incorporated into the source fingerprint.
- **Destination Fingerprint:** Keyed per source/destination pair, including relative paths, sizes, contents, and last modification timestamps.
- **Commit Logic:** `copyAddons` can be recursive. A thread-local pass counter tracks recursion depth. Only the outermost normal return commits the accumulated cache updates.
- **Error Handling & Abort:** Any uncaught exception within the pass invalidates the cache transaction, rethrows the original exception, and discards any partial cache changes.
- **Storage:** Saved locally in the game directory (e.g., `.nco-addon-cache.json` or equivalent managed by `AddonCopyCache`), written atomically via temporary files.

## Fallback Conditions
Cache hits are rejected and standard copying is performed if:
- Input source tree or destination directory is missing or corrupted.
- Fingerprints differ from recorded cache entries.
- Symlinks or unsupported filesystem entries are encountered.
- Any IO exception or unexpected error occurs during validation.
