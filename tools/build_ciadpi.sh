#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

SOURCE=app/src/main/jni/byedpi
TOOLCHAIN="${ANDROID_HOME:?}/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUTPUT=app/src/main/jniLibs
test "$(git -C "$SOURCE" rev-parse HEAD)" = "$(git rev-parse "HEAD:$SOURCE")"

for mapping in 'arm64-v8a:aarch64-linux-android26' 'armeabi-v7a:armv7a-linux-androideabi26' 'x86_64:x86_64-linux-android26' 'x86:i686-linux-android26'; do
    abi="${mapping%%:*}"
    compiler="${mapping#*:}"
    mkdir -p "$OUTPUT/$abi"
    "$TOOLCHAIN/$compiler-clang" -D_DEFAULT_SOURCE -std=gnu99 -O2 -fPIE -pie \
        -Wl,-z,max-page-size=16384 \
        "$SOURCE"/{packets,main,conev,proxy,desync,mpool,extend}.c \
        -o "$OUTPUT/$abi/libciadpi_exec.so"
done
