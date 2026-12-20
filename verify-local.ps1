param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$NcoJarPath = '',
    [string]$InstancePath = ''
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrEmpty($JdkHome)) {
    $javacPath = (Get-Command javac -ErrorAction SilentlyContinue).Source
    if ($javacPath) {
        $JdkHome = Split-Path (Split-Path $javacPath -Parent) -Parent
    }
}

if ([string]::IsNullOrEmpty($JdkHome) -or -not (Test-Path (Join-Path $JdkHome 'bin\javap.exe'))) {
    throw "JDK 8 home directory could not be determined. Please specify -JdkHome (e.g., -JdkHome 'C:\Program Files\Java\jdk1.8.0_202')."
}

$javap = Join-Path $JdkHome 'bin\javap.exe'
$jarTool = Join-Path $JdkHome 'bin\jar.exe'

if (-not (Test-Path $javap)) { throw "javap.exe not found under JDK: $JdkHome" }
if (-not (Test-Path $jarTool)) { throw "jar.exe not found under JDK: $JdkHome" }

$env:JAVA_HOME = $JdkHome
$env:PATH = (Join-Path $JdkHome 'bin') + ';' + $env:PATH

$javaVersion = & {
    $tempErr = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        (& java -version 2>&1 | Out-String)
    } finally {
        $ErrorActionPreference = $tempErr
    }
}
if ($javaVersion -notmatch '1\.8\.') {
    throw "Expected Java 8 runtime. Active Java was: $javaVersion"
}

Write-Host '[1/3] Locating the NCO JAR containing ScriptAddonHandler.class...'
if ([string]::IsNullOrEmpty($NcoJarPath)) {
    if (-not [string]::IsNullOrEmpty($InstancePath) -and (Test-Path (Join-Path $InstancePath 'mods'))) {
        $modJars = Get-ChildItem -Path (Join-Path $InstancePath 'mods') -Filter '*.jar' -File -Recurse
        foreach ($candidate in $modJars) {
            $entries = & $jarTool tf $candidate.FullName 2>$null
            if ($LASTEXITCODE -eq 0 -and $entries -contains 'nc/handler/ScriptAddonHandler.class') {
                $NcoJarPath = $candidate.FullName
                break
            }
        }
    }
}

if ([string]::IsNullOrEmpty($NcoJarPath) -or -not (Test-Path $NcoJarPath)) {
    throw "NCO JAR containing nc/handler/ScriptAddonHandler.class was not found. Please provide -NcoJarPath 'C:\path\to\nuclearcraft.jar' or -InstancePath 'C:\path\to\minecraft'."
}
Write-Host "Found NCO JAR: $NcoJarPath"

$diagnostics = Join-Path $PSScriptRoot 'build\diagnostics'
New-Item -ItemType Directory -Path $diagnostics -Force | Out-Null
$dumpFile = Join-Path $diagnostics 'ScriptAddonHandler-javap.txt'
$dump = (& $javap -classpath $NcoJarPath -p -s -c -l nc.handler.ScriptAddonHandler 2>&1 | Out-String)
if ($LASTEXITCODE -ne 0) { throw "javap failed: $dump" }
Set-Content -Path $dumpFile -Value $dump -Encoding UTF8
Write-Host "Saved bytecode report: $dumpFile"
Write-Host 'Relevant method and copy call lines:'
$dump -split "`r?`n" | Select-String -Pattern 'copyAddons|construct|FileUtils\.copyDirectory' -Context 2,3 | ForEach-Object { Write-Host $_ }

Write-Host '[2/3] Building NCOAddonOptimizer with Java 8 and running Gradle checks...'
& (Join-Path $PSScriptRoot 'build.bat')
if ($LASTEXITCODE -ne 0) { throw "build.bat failed with exit code $LASTEXITCODE" }

Write-Host '[3/3] Confirming the Coremod artifact and manifest entries...'
$artifact = Join-Path $PSScriptRoot 'build\libs\NCOAddonOptimizer.jar'
if (-not (Test-Path $artifact)) { throw "Build reported success but artifact was not found: $artifact" }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::OpenRead($artifact)
try {
    $manifestEntry = $archive.GetEntry('META-INF/MANIFEST.MF')
    if ($null -eq $manifestEntry) { throw 'Built JAR does not contain META-INF/MANIFEST.MF.' }
    $stream = $manifestEntry.Open()
    try {
        $reader = New-Object System.IO.StreamReader($stream)
        try { $manifestText = $reader.ReadToEnd() }
        finally { $reader.Dispose() }
    }
    finally { $stream.Dispose() }
}
finally { $archive.Dispose() }
if ($manifestText -notmatch 'FMLCorePlugin: com\.ncoaddonoptimizer\.core\.OptimizerCorePlugin') {
    throw 'Built JAR is missing the FMLCorePlugin manifest attribute.'
}
Write-Host "BUILD COMPLETE: $artifact"
Write-Host 'No files in any Minecraft instance were changed. No game launch was performed.'
