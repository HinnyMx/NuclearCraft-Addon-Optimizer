# Changelog

All notable changes to this project will be documented in this file.

## [0.2.0-dev] - 2026-12-16

### Added
- Coremod (`OptimizerCorePlugin`) entry point for Forge 1.12.2.
- ASM-based bytecode transformer (`NCOAddonTransformer`) targeting specific `FileUtils.copyDirectory` callsites in `ScriptAddonHandler`.
- Thread-safe recursive pass management and atomic cache persistence in `AddonCopyCache` and `TreeHasher`.
- Comprehensive self-tests (`CacheSelfTest`, `TransformerSelfTest`) integrated into Gradle `check`.
- Build (`build.bat`) and local verification (`verify-local.ps1`) scripts.
