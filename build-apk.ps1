$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$RustDir = Join-Path $Root "rust\mbrowser-core"
$AndroidDir = Join-Path $Root "android"
$JniLibs = Join-Path $AndroidDir "app\src\main\jniLibs"

$Jdk17 = "C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"
if (Test-Path $Jdk17) { $env:JAVA_HOME = $Jdk17 }
$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
if (Test-Path $Sdk) { $env:ANDROID_HOME = $Sdk }
$NdkBin = "$Sdk\ndk\27.2.12479018\toolchains\llvm\prebuilt\windows-x86_64\bin"

Write-Host "[1/3] Ensuring Android Rust targets..."
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

Write-Host "[2/3] Cross-compiling libmbrowser_core.so for arm64-v8a, armeabi-v7a, x86_64..."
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
    cargo build --release --target aarch64-linux-android
    cargo build --release --target armv7-linux-androideabi
    cargo build --release --target x86_64-linux-android
} finally {
    Pop-Location
}

New-Item -ItemType Directory -Force -Path "$JniLibs\arm64-v8a", "$JniLibs\armeabi-v7a", "$JniLibs\x86_64" | Out-Null
Copy-Item "$RustDir\target\aarch64-linux-android\release\libmbrowser_core.so" "$JniLibs\arm64-v8a\libmbrowser_core.so" -Force
Copy-Item "$RustDir\target\armv7-linux-androideabi\release\libmbrowser_core.so" "$JniLibs\armeabi-v7a\libmbrowser_core.so" -Force
Copy-Item "$RustDir\target\x86_64-linux-android\release\libmbrowser_core.so" "$JniLibs\x86_64\libmbrowser_core.so" -Force

Write-Host "[3/3] Building Android Debug APK..."
Push-Location $AndroidDir
try {
    $GradleBin = if (Test-Path ".\gradlew.bat") {
        ".\gradlew.bat"
    } elseif (Get-Command gradle -ErrorAction SilentlyContinue) {
        "gradle"
    } else {
        Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists" -Recurse -Filter "gradle.bat" | Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $GradleBin) { throw "Gradle binary not found" }
    & $GradleBin testDebugUnitTest assembleDebug --no-daemon
} finally {
    Pop-Location
}

Write-Host "Done! APK: $AndroidDir\app\build\outputs\apk\debug\app-debug.apk"
