#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK_DIR="${ANDROID_NDK_HOME:-/home/djehauti/Android/Sdk/ndk/28.2.13676358}"
CMAKE_BIN="${CMAKE_BIN:-/usr/bin/cmake}"
TOOLCHAIN="$NDK_DIR/build/cmake/android.toolchain.cmake"
LLVM_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"

OPUS_VERSION="1.5.2"
OPUS_URL="https://downloads.xiph.org/releases/opus/opus-${OPUS_VERSION}.tar.gz"
WORK_DIR="/tmp/watchtalk-opus-build"
TARBALL="$WORK_DIR/opus-${OPUS_VERSION}.tar.gz"
SRC_DIR="$WORK_DIR/opus-${OPUS_VERSION}"
JNI_SRC="$ROOT_DIR/app/src/main/cpp/watchtalk_opus_jni.c"
OUT_BASE="$ROOT_DIR/app/src/main/jniLibs"

mkdir -p "$WORK_DIR" "$OUT_BASE"

if [[ ! -f "$TARBALL" ]]; then
  echo "Downloading $OPUS_URL..."
  curl -fSL "$OPUS_URL" -o "$TARBALL"
fi

if [[ ! -d "$SRC_DIR" ]]; then
  echo "Extracting $TARBALL..."
  tar -xzf "$TARBALL" -C "$WORK_DIR"
fi

build_abi() {
  local ABI="$1"
  local CLANG="$LLVM_BIN/$2"
  shift 2
  local EXTRA_CMAKE_ARGS=("$@")
  local BUILD_DIR="$WORK_DIR/build-$ABI"
  local OUT_DIR="$OUT_BASE/$ABI"
  local OUT_SO="$OUT_DIR/libwatchtalk_opus.so"

  echo "=== Building libwatchtalk_opus.so for $ABI ==="
  mkdir -p "$BUILD_DIR" "$OUT_DIR"

  "$CMAKE_BIN" -S "$SRC_DIR" -B "$BUILD_DIR" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM=android-30 \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF \
    -DOPUS_BUILD_TESTING=OFF \
    -DOPUS_BUILD_PROGRAMS=OFF \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    "${EXTRA_CMAKE_ARGS[@]}"

  "$CMAKE_BIN" --build "$BUILD_DIR" --target opus -j"$(nproc)"

  "$CLANG" -O3 -shared -fPIC \
    -I"$SRC_DIR/include" \
    "$JNI_SRC" \
    "$BUILD_DIR/libopus.a" \
    -Wl,-z,max-page-size=16384 \
    -Wl,--gc-sections \
    -s -lm \
    -o "$OUT_SO"

  echo "Built $OUT_SO ($(stat -c%s "$OUT_SO") bytes)"
}

build_abi "armeabi-v7a" "armv7a-linux-androideabi30-clang" -DANDROID_ARM_NEON=ON
build_abi "arm64-v8a" "aarch64-linux-android30-clang"
build_abi "x86_64" "x86_64-linux-android30-clang"

echo "=== Verifying JNI exports for armeabi-v7a ==="
"$LLVM_BIN/llvm-nm" -D --defined-only "$OUT_BASE/armeabi-v7a/libwatchtalk_opus.so" | grep NativeOpus
