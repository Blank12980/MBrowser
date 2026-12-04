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
if (Test-Path "$Jbr\bin\java.exe") { $env:JAVA_HOME = $Jbr }
elseif (Test-Path $Jdk17) { $env:JAVA_HOME = $Jdk17 }
$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
if (Test-Path $Sdk) { $env:ANDROID_HOME = $Sdk }
$NdkBin = "$Sdk\ndk\27.2.12479018\toolchains\llvm\prebuilt\windows-x86_64\bin"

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
    foreach ($t in $RustTargets) {
        cargo build --release --target $t.Triple
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $($t.Triple) ($LASTEXITCODE)" }
    }
} finally {
    Pop-Location
}

foreach ($t in $RustTargets) {
    New-Item -ItemType Directory -Force -Path "$JniLibs\$($t.Abi)" | Out-Null
    Copy-Item "$RustDir\target\$($t.Triple)\release\libmbrowser_core.so" "$JniLibs\$($t.Abi)\libmbrowser_core.so" -Force
}

$BuildVariant = if ($Release) { "Release" } else { "Debug" }
$GradleTasks = if ($Release) { @("testDebugUnitTest", "assembleRelease") } else { @("testDebugUnitTest", "assembleDebug") }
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
            Sort-Object FullName -Descending |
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
Write-Host "Done! APK: $ApkPath"
