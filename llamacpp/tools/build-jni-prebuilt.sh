#!/bin/bash
# Builds libpa_llama.so (src/main/cpp/pa_llama.c) WITHOUT the Android NDK, against the official prebuilt llama.cpp
# Android libraries of the pinned release, for measuring the engine on the tablet when no NDK is installed.
# The real build is the module's CMake one (see build.gradle.kts); this is a stand-in that produces the same JNI
# bridge, linked to the release's own libllama.so / libggml*.so instead of ones compiled into the APK.
#
#   llamacpp/tools/build-jni-prebuilt.sh LLAMA_SRC PREBUILT_DIR LIBC_SO OUT_DIR
#
#   LLAMA_SRC     llama.cpp source at the pinned tag (v1.1.0), for llama.h and ggml-backend.h
#   PREBUILT_DIR  llama-b12774-bin-android-arm64 (gh release download b12774 --repo ggml-org/llama.cpp
#                 -p 'llama-b12774-bin-android-arm64.tar.gz'), for libllama.so, libggml.so, libggml-base.so;
#                 release v1.1.0 has no binaries of its own, they are on build b12774, the same commit
#   LIBC_SO       the tablet's libc.so to link against (adb pull /apex/com.android.runtime/lib64/bionic/libc.so)
#   OUT_DIR       where libpa_llama.so goes
#
# Needs: Apple clang (any clang with the AArch64 target), rust-lld (rustup's, used as ld.lld), a JDK for jni.h.
# libc is reached through the few declarations in stub-include/, so only C functions bionic has had since API 23
# may be used in pa_llama.c (malloc, calloc, realloc, free, memcpy, memcmp, strlen, snprintf, fopen, fread,
# fwrite, fclose, fputs, fgets, strchr, strcspn, strtoul, madvise, stderr).
set -e
SRC=$1; PRE=$2; LIBC=$3; OUT=$4
[ -n "$OUT" ] || { sed -n '2,20p' "$0"; exit 2; }
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=${JAVA_HOME:-$(/usr/libexec/java_home)}
LLD=${LLD:-$(ls "$HOME"/.rustup/toolchains/*/lib/rustlib/*/bin/gcc-ld/ld.lld 2>/dev/null | head -1)}
[ -x "$LLD" ] || { echo "no ld.lld (rustup's rust-lld) found; set LLD=" >&2; exit 1; }
mkdir -p "$OUT"
TMP=$(mktemp -d)
nice -n 19 clang -target aarch64-linux-android33 -march=armv8.2-a -ffreestanding -fPIC -O2 -fvisibility=hidden \
  -Wall -Wextra -Wno-unused-parameter \
  -isystem "$HERE/stub-include" -I "$JDK/include" -I "$JDK/include/darwin" \
  -I "$SRC/include" -I "$SRC/ggml/include" \
  -c "$HERE/../src/main/cpp/pa_llama.c" -o "$TMP/pa_llama.o"
mkdir -p "$TMP/lib"
cp "$LIBC" "$TMP/lib/libc.so"
"$LLD" -shared -soname libpa_llama.so --hash-style=gnu --build-id -z max-page-size=16384 -z noexecstack \
  --no-undefined --allow-shlib-undefined \
  -o "$OUT/libpa_llama.so" "$TMP/pa_llama.o" \
  -L "$PRE" -L "$TMP/lib" -lllama -lggml -lggml-base -lc
rm -r "$TMP"
ls -la "$OUT/libpa_llama.so"
