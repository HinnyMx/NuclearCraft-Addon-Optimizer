# NCOAddonOptimizer

`NCOAddonOptimizer` is a standalone Minecraft Forge 1.12.2 Coremod (FMLCorePlugin) designed to eliminate redundant addon resource copying during the startup of **NuclearCraft: Overhauled (2o.9.7)**.

## What it optimizes / What it does not optimize

### Optimized
- Intercepts specific `org.apache.commons.io.FileUtils.copyDirectory(File, File)` calls within `nc.handler.ScriptAddonHandler.copyAddons()` and `construct()` methods.
- Maintains a robust lifecycle cache (`AddonCopyCache`) based on source tree fingerprints (relative paths, sizes, contents, and source class hash) and destination validation.
- Skips redundant copy operations when inputs and outputs are verified to be consistent with previous runs.

### Not Optimized (Retains original behavior)
- Does not skip `construct()` or `copyAddons()` control flow as a whole.
- Does not modify or replace the NuclearCraft mod JAR or any addon files.
- Does not optimize `IOHelper.appendFile()`, `.temp` / `.contenttweaker` directory deletion steps, or unrelated file operations.
- Falls back automatically to standard Commons IO copying on any cache miss, mismatch, missing cache, or exception.

## Operation & Lifecycle

1. **Cache Miss (First Run or Changed Addons):** Executes the original copy operation and records input/destination fingerprints upon successful completion.
2. **Commit:** Only commits cache state upon successful completion of the outermost pass. Exceptions or interruptions invalidate the pass and prevent partial cache recording.
3. **Cache Hit (Subsequent Runs):** Skips the verified copy operation when current source and destination fingerprints match the recorded cache state.

## Runtime Performance Comparison

In a test instance environment (Windows 11 / Java 8 / Forge 14.23.5.2860 / NuclearCraft: Overhauled 2o.9.7), benchmark logs recorded:

| Metric | Cache Miss (Standard Copy) | Cache Hit (Optimized) |
|---|---:|---:|
| LaunchWrapper Start | 19:47:02 | 20:36:22 |
| Forge Mod Loader Load Complete | 20:06:16 | 20:38:33 |
| Time Elapsed | 19m 14s | 2m 11s |

- **Time Difference:** 17 minutes 03 seconds reduction (approx. 88.6% time saved, ~8.8x speedup).
- **Important Limitations & Constraints:**
  - This is a single pair of test runs in a specific test instance and does not represent a statistical average.
  - Measured interval spans from LaunchWrapper initialization to Forge Mod Loader completion, not the entire game launch or title screen.
  - Measured with a test mod set containing 5 mods, not a large 435-mod production modpack.
  - Results depend heavily on hardware, disk I/O, antivirus activity, and mod configuration; no specific speedup is guaranteed in all environments.

## Supported Environment

- **Minecraft:** 1.12.2
- **Minecraft Forge:** 14.23.5.2860 (or compatible 1.12.2 Forge)
- **Java:** Java 8 (JDK / JRE 1.8)
- **Target Mod:** NuclearCraft: Overhauled 2o.9.7

## Documentation

- [Technical Specification](docs/SPECIFICATION.md)
- [Installation Guide](docs/INSTALLATION.md)
- [Build Instructions](docs/BUILDING.md)

## Issue Reporting

When reporting issues, please provide:
- Forge log file (`logs/fml-client-latest.log` or similar)
- Optimizer log file (`logs/nco-addon-optimizer.log`)
- Mod list and NuclearCraft version

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.
