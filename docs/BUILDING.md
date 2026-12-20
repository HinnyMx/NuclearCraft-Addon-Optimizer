# Building Instructions

## Requirements
- **Java Development Kit (JDK) 8**: Ensure `JAVA_HOME` points to a valid JDK 8 installation and `javac` / `java` are available on your system `PATH`.
- **Gradle**: The project includes `build.bat` which automatically downloads and uses the pinned Gradle 4.10.3 distribution into a local `tools/` directory.

## Build Commands (Windows)
Open a command prompt or PowerShell in the repository root directory and run:

```cmd
build.bat
```

Or via PowerShell:

```powershell
.\build.bat
```

## What the Build Script Does
1. Validates that Java 8 (`1.8.x`) compiler and runtime are active.
2. Downloads and extracts Gradle 4.10.3 locally (if not already present).
3. Resolves required Maven dependencies (MinecraftForge, LaunchWrapper, ASM).
4. Compiles Java sources, runs unit tests (`CacheSelfTest`, `TransformerSelfTest`), and executes Gradle `check`.
5. Outputs the built Coremod JAR to `build/libs/NCOAddonOptimizer.jar`.

## Artifact Verification
The generated JAR contains the compiled Coremod classes, resources, and a manifest configured with:
- `FMLCorePlugin`: `com.ncoaddonoptimizer.core.OptimizerCorePlugin`
- `Implementation-Version`: matches project version (e.g., `0.2.0-dev`)
