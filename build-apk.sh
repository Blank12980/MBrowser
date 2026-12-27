#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
RUST_DIR="$ROOT_DIR/rust/mbrowser-core"
ANDROID_DIR="$ROOT_DIR/android"
JNI_LIBS="$ANDROID_DIR/app/src/main/jniLibs"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" ]]; then
    echo "Error: ANDROID_HOME or ANDROID_SDK_ROOT must be set." >&2
    exit 1
fi
export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
export ANDROID_NDK_HOME="$SDK_DIR/ndk/27.2.12479018"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
test -f "$ANDROID_NDK_HOME/source.properties"

echo "[1/3] Installing Android Rust targets..."
rustup target add aarch64-linux-android

echo "[2/3] Testing and cross-compiling libmbrowser_core.so via cargo-ndk..."
mkdir -p "$JNI_LIBS"
find "$JNI_LIBS" -mindepth 1 -maxdepth 1 -type d -exec rm -rf {} +
(cd "$RUST_DIR" && cargo test --locked && cargo ndk --platform 26 -t arm64-v8a -o "$JNI_LIBS" build --release --locked)

echo "[3/3] Building Android APK..."
(cd "$ANDROID_DIR" && ./gradlew test testDebugUnitTest :app:assembleDebug -PmbrowserAbis=arm64-v8a)

APK_PATH="$ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
OBJDUMP=""
for candidate in "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-objdump; do
    if [[ -x "$candidate" ]]; then
        OBJDUMP="$candidate"
        break
    fi
done
if [[ -z "$OBJDUMP" ]] && command -v llvm-objdump >/dev/null 2>&1; then
    OBJDUMP="$(command -v llvm-objdump)"
fi
if [[ -n "$OBJDUMP" ]]; then
    echo "Verifying 16 KiB ELF alignment with $OBJDUMP..."
    check_elf_16k() {
        local library="$1"
        "$OBJDUMP" -p "$library" | awk '/^[[:space:]]*LOAD/ { seen=1; sub(/.*\*\*/, "", $0); if ($1 < 14) bad=1 } END { exit !seen || bad }' || {
            echo "$library has an unaligned ELF load segment" >&2
            exit 1
        }
    }
    for library in "$JNI_LIBS"/*/*.so; do
        test -f "$library"
        check_elf_16k "$library"
    done
    if [[ -f "$APK_PATH" ]] && command -v unzip >/dev/null 2>&1; then
        unpacked="$(mktemp -d)"
        trap 'rm -rf "$unpacked"' EXIT
        unzip -q "$APK_PATH" 'lib/*/*.so' -d "$unpacked"
        for library in "$unpacked"/lib/*/*.so; do
            test -f "$library"
            check_elf_16k "$library"
        done
    fi
else
    echo "Warning: llvm-objdump not found; skipping 16 KiB ELF alignment check." >&2
fi

echo "Done! APK path: $APK_PATH"
