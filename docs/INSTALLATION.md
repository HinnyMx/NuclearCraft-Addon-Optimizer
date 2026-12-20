# Installation Guide

## Prerequisites
- Minecraft 1.12.2
- Minecraft Forge (recommended: 14.23.5.2860)
- Java 8 (JDK / JRE 1.8)
- NuclearCraft: Overhauled (tested with version 2o.9.7)

## Installation Steps
1. Build `NCOAddonOptimizer.jar` from source (see [Building Instructions](BUILDING.md)) or obtain a built release artifact.
2. Place `NCOAddonOptimizer.jar` directly into your Minecraft instance's `mods` folder (alongside NuclearCraft).
3. Launch Minecraft.
   - **First Run:** A cache miss occurs. NCO performs its standard addon copying, and `NCOAddonOptimizer` records valid verification fingerprints upon successful completion.
   - **Subsequent Runs:** If addons remain unchanged, `NCOAddonOptimizer` detects a cache hit and skips redundant copy operations, significantly reducing startup time.

## Verification via Logs
Check your instance's `logs/fml-client-latest.log` and `logs/nco-addon-optimizer.log` for log entries indicating cache hit/miss status and coremod loading.

## Uninstallation & Cache Cleanup
- **Removing the Mod:** Simply delete `NCOAddonOptimizer.jar` from your `mods` folder. NuclearCraft will revert to its standard startup behavior without errors.
- **Clearing Cache:** You can safely delete optimizer cache files generated in your instance directory if you wish to force a fresh scan. Do not delete NuclearCraft user data or configuration files unrelated to the optimizer cache.
