#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"
SRC="$(mktemp -d)"
trap 'rm -rf "$SRC"' EXIT
git clone --quiet --depth 1 --branch v72.13 https://github.com/bol-van/zapret.git "$SRC/source"
test "$(git -C "$SRC/source" rev-parse HEAD)" = "87e058624c72863db53bdaf7fb6f16576dddb6ab"
TOOLCHAIN="${ANDROID_HOME:?}/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin"
for mapping in 'arm64-v8a:aarch64-linux-android26' 'armeabi-v7a:armv7a-linux-androideabi26' 'x86_64:x86_64-linux-android26' 'x86:i686-linux-android26'; do
    abi="${mapping%%:*}"
    compiler="${mapping#*:}"
    make -C "$SRC/source/tpws" android CC="$TOOLCHAIN/$compiler-clang" CFLAGS="-std=gnu99 -Os -fPIE -ffunction-sections -fdata-sections" LDFLAGS="-pie -Wl,-z,max-page-size=16384"
    mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
    cp "$SRC/source/tpws/tpws" "$ROOT/app/src/main/jniLibs/$abi/libtpws_exec.so"
done
cp "$SRC/source/docs/LICENSE.txt" "$ROOT/app/src/main/assets/licenses/Zapret-tpws.txt"
