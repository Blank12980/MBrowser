#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
RUST_DIR="$ROOT_DIR/rust/mbrowser-core"
ANDROID_DIR="$ROOT_DIR/android"
JNI_LIBS="$ANDROID_DIR/app/src/main/jniLibs"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" ]]; then
    echo 'Set ANDROID_HOME to the Android SDK directory.' >&2
    exit 1
fi
export ANDROID_NDK_HOME="$SDK_DIR/ndk/27.2.12479018"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
test -f "$ANDROID_NDK_HOME/source.properties"

echo "[1/3] Installing Android Rust targets..."
rustup target add aarch64-linux-android

echo "[2/3] Cross-compiling libmbrowser_core.so via cargo-ndk..."
mkdir -p "$JNI_LIBS"
(cd "$RUST_DIR" && cargo ndk --platform 26 -t arm64-v8a -o "$JNI_LIBS" build --release --locked)

echo "[3/3] Building Android APK..."
(cd "$ANDROID_DIR" && ./gradlew :app:testDebugUnitTest :app:assembleDebug)

echo "Done! APK path: $ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
