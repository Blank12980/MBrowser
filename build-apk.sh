#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
RUST_DIR="$ROOT_DIR/rust/mbrowser-core"
ANDROID_DIR="$ROOT_DIR/android"
JNI_LIBS="$ANDROID_DIR/app/src/main/jniLibs"

echo "[1/3] Installing Android Rust targets..."
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

echo "[2/3] Cross-compiling libmbrowser_core.so via cargo-ndk..."
mkdir -p "$JNI_LIBS"
(cd "$RUST_DIR" && cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o "$JNI_LIBS" build --release)

echo "[3/3] Building Android APK..."
(cd "$ANDROID_DIR" && ./gradlew testDebugUnitTest assembleDebug)

echo "Done! APK path: $ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
