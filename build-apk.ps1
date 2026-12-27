param(
    [string]$Abis = "arm64-v8a",
    [switch]$Release,
    [switch]$UseGradleProxy
)

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$RustDir = Join-Path $Root "rust\mbrowser-core"
$AndroidDir = Join-Path $Root "android"
$JniLibs = Join-Path $AndroidDir "app\src\main\jniLibs"

$Jbr = "C:\Program Files\Android\Android Studio\jbr"
$Jdk17 = "C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"
if (-not $env:JAVA_HOME) {
    if (Test-Path "$Jbr\bin\java.exe") { $env:JAVA_HOME = $Jbr }
    elseif (Test-Path "$Jdk17\bin\java.exe") { $env:JAVA_HOME = $Jdk17 }
}
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    throw "JAVA_HOME is not set to a valid JDK installation."
}

$Sdk = if ($env:ANDROID_HOME) {
    $env:ANDROID_HOME
} elseif ($env:ANDROID_SDK_ROOT) {
    $env:ANDROID_SDK_ROOT
} else {
    "$env:LOCALAPPDATA\Android\Sdk"
}
if (-not $Sdk -or -not (Test-Path $Sdk)) {
    throw "Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT."
}
$env:ANDROID_HOME = $Sdk
$env:ANDROID_SDK_ROOT = $Sdk
$NdkRoot = Join-Path $Sdk "ndk\27.2.12479018"
if (-not (Test-Path (Join-Path $NdkRoot "source.properties"))) {
    throw "Android NDK 27.2.12479018 not found at $NdkRoot"
}
$NdkBin = Join-Path $NdkRoot "toolchains\llvm\prebuilt\windows-x86_64\bin"

function Assert-Elf16KAlignment {
    param(
        [string]$ObjdumpPath,
        [string]$LibraryPath,
        [string]$Label
    )
    $Output = & $ObjdumpPath -p $LibraryPath
    if ($LASTEXITCODE -ne 0) { throw "llvm-objdump failed for $Label ($LASTEXITCODE)" }
    $Seen = $false
    foreach ($line in $Output) {
        if ($line -match '^\s*LOAD\b.*\*\*(\d+)\s*$') {
            $Seen = $true
            if ([int]$Matches[1] -lt 14) {
                throw "$Label has an unaligned ELF LOAD segment (2**$($Matches[1]))"
            }
        }
    }
    if (-not $Seen) {
        throw "No ELF LOAD segments found in $Label"
    }
}

$SelectedAbis = $Abis.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { $_ }
if (-not $SelectedAbis) { $SelectedAbis = @("arm64-v8a") }
$AbiToRust = @{
    "arm64-v8a" = "aarch64-linux-android"
    "armeabi-v7a" = "armv7-linux-androideabi"
    "x86_64" = "x86_64-linux-android"
}
$RustTargets = @()
foreach ($abi in $SelectedAbis) {
    if (-not $AbiToRust.ContainsKey($abi)) { throw "Unsupported ABI: $abi" }
    $RustTargets += [PSCustomObject]@{ Abi = $abi; Triple = $AbiToRust[$abi] }
}

Write-Host "[1/3] Ensuring Android Rust targets: $($RustTargets.Triple -join ', ')..."
rustup target add @($RustTargets.Triple)
if ($LASTEXITCODE -ne 0) { throw "rustup target add failed ($LASTEXITCODE)" }

Write-Host "[2/3] Cross-compiling libmbrowser_core.so for $($SelectedAbis -join ', ')..."
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$NdkBin\aarch64-linux-android26-clang.cmd"
$env:CC_aarch64_linux_android = "$NdkBin\aarch64-linux-android26-clang.cmd"
$env:AR_aarch64_linux_android = "$NdkBin\llvm-ar.exe"

$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER = "$NdkBin\armv7a-linux-androideabi26-clang.cmd"
$env:CC_armv7_linux_androideabi = "$NdkBin\armv7a-linux-androideabi26-clang.cmd"
$env:AR_armv7_linux_androideabi = "$NdkBin\llvm-ar.exe"

$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = "$NdkBin\x86_64-linux-android26-clang.cmd"
$env:CC_x86_64_linux_android = "$NdkBin\x86_64-linux-android26-clang.cmd"
$env:AR_x86_64_linux_android = "$NdkBin\llvm-ar.exe"

Push-Location $RustDir
try {
    cargo test --locked
    if ($LASTEXITCODE -ne 0) { throw "cargo test failed ($LASTEXITCODE)" }
    foreach ($t in $RustTargets) {
        cargo build --release --locked --target $t.Triple
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $($t.Triple) ($LASTEXITCODE)" }
    }
} finally {
    Pop-Location
}

if (Test-Path $JniLibs) {
    Get-ChildItem -Path $JniLibs -Directory | Remove-Item -Recurse -Force
}
foreach ($t in $RustTargets) {
    New-Item -ItemType Directory -Force -Path "$JniLibs\$($t.Abi)" | Out-Null
    Copy-Item "$RustDir\target\$($t.Triple)\release\libmbrowser_core.so" "$JniLibs\$($t.Abi)\libmbrowser_core.so" -Force
}

$BuildVariant = if ($Release) { "Release" } else { "Debug" }
$GradleTasks = if ($Release) { @("test", "testDebugUnitTest", "assembleRelease") } else { @("test", "testDebugUnitTest", "assembleDebug") }
Write-Host "[3/3] Building Android $BuildVariant APK (ABIs: $($SelectedAbis -join ', '))..."
$PreviousGradleOpts = $env:GRADLE_OPTS
Push-Location $AndroidDir
try {
    $GradleBin = if (Test-Path ".\gradlew.bat") {
        ".\gradlew.bat"
    } elseif (Get-Command gradle -ErrorAction SilentlyContinue) {
        "gradle"
    } else {
        Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists" -Recurse -Filter "gradle.bat" |
            Sort-Object {
                if ($_.FullName -match 'gradle-(\d+(?:\.\d+)*)') {
                    $parts = $Matches[1].Split('.')
                    $padded = @(0, 0, 0, 0)
                    for ($i = 0; $i -lt [Math]::Min($parts.Length, 4); $i++) {
                        $padded[$i] = [int]$parts[$i]
                    }
                    '{0:D8}.{1:D8}.{2:D8}.{3:D8}' -f $padded[0], $padded[1], $padded[2], $padded[3]
                } else {
                    '00000000.00000000.00000000.00000000'
                }
            } -Descending |
            Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $GradleBin) { throw "Gradle binary not found" }
    $GradleArgs = @($GradleTasks) + @("-PmbrowserAbis=$($SelectedAbis -join ',')", "--no-daemon")
    if (-not $UseGradleProxy) {
        $DirectGradleOpts = @(
            "-Dhttp.nonProxyHosts=*",
            "-Dhttps.nonProxyHosts=*",
            "-DsystemProp.http.nonProxyHosts=*",
            "-DsystemProp.https.nonProxyHosts=*"
        )
        $GradleArgs += $DirectGradleOpts
        $env:GRADLE_OPTS = (@($PreviousGradleOpts) + $DirectGradleOpts -join ' ').Trim()
    }
    & $GradleBin @GradleArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }
} finally {
    $env:GRADLE_OPTS = $PreviousGradleOpts
    Pop-Location
}

$ApkPath = if ($Release) { "$AndroidDir\app\build\outputs\apk\release\app-release-unsigned.apk" } else { "$AndroidDir\app\build\outputs\apk\debug\app-debug.apk" }
$ObjdumpPath = Join-Path $NdkBin "llvm-objdump.exe"
if (-not (Test-Path $ObjdumpPath)) {
    $ObjdumpCmd = Get-Command llvm-objdump -ErrorAction SilentlyContinue
    if ($ObjdumpCmd) { $ObjdumpPath = $ObjdumpCmd.Source }
}
if ($ObjdumpPath -and (Test-Path $ObjdumpPath)) {
    Write-Host "Verifying 16 KiB ELF alignment with $ObjdumpPath..."
    foreach ($t in $RustTargets) {
        $AbiLibs = Get-ChildItem -Path (Join-Path $JniLibs $t.Abi) -Filter "*.so" -File -ErrorAction SilentlyContinue
        foreach ($so in $AbiLibs) {
            Assert-Elf16KAlignment -ObjdumpPath $ObjdumpPath -LibraryPath $so.FullName -Label $so.FullName
        }
    }
    if (Test-Path $ApkPath) {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $TempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("mbrowser-elf-" + [guid]::NewGuid().ToString("N"))
        try {
            $Zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
            try {
                foreach ($entry in $Zip.Entries) {
                    if ($entry.FullName -match '^lib/[^/]+/[^/]+\.so$') {
                        $Dest = Join-Path $TempDir ($entry.FullName -replace '/', '\')
                        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Dest) | Out-Null
                        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $Dest, $true)
                    }
                }
            } finally {
                $Zip.Dispose()
            }
            if (Test-Path $TempDir) {
                foreach ($so in Get-ChildItem -Path $TempDir -Recurse -Filter "*.so" -File) {
                    Assert-Elf16KAlignment -ObjdumpPath $ObjdumpPath -LibraryPath $so.FullName -Label "APK:$($so.Name)"
                }
            }
        } finally {
            if (Test-Path $TempDir) { Remove-Item -Recurse -Force $TempDir }
        }
    }
} else {
    Write-Warning "llvm-objdump not found; skipping 16 KiB ELF alignment check."
}
Write-Host "Done! APK: $ApkPath"
