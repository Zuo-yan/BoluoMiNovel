#!/bin/sh
set -eu
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$HOME/android-sdk/ndk/26.3.11579264}}"
exec "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" "$@"
