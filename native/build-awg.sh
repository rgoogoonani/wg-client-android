#!/usr/bin/env bash
# Cross-compiles the AmneziaWG bridge (native/awg) into libawg.so for Android.
# Usage: build-awg.sh <out-jniLibs-dir> [abi...]
# Needs: Go (version from native/awg/go.mod, auto-downloaded), ANDROID_NDK_HOME.
set -euo pipefail
OUT=$(mkdir -p "${1:?output dir}" && cd "$1" && pwd)
shift || true
ABIS=${*:-"arm64-v8a armeabi-v7a x86_64 x86"}
API=${ANDROID_MIN_API:-26}
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
[ -n "$NDK" ] || { echo "ANDROID_NDK_HOME not set" >&2; exit 1; }
HOST_TAG=linux-x86_64
case "$(uname -s)" in Darwin) HOST_TAG=darwin-x86_64;; esac
TC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
SRC="$(cd "$(dirname "$0")/awg" && pwd)"
for ABI in $ABIS; do
  case $ABI in
    arm64-v8a)   GOARCH=arm64; CC=aarch64-linux-android$API-clang; GOARM= ;;
    armeabi-v7a) GOARCH=arm;   CC=armv7a-linux-androideabi$API-clang; GOARM=7 ;;
    x86_64)      GOARCH=amd64; CC=x86_64-linux-android$API-clang; GOARM= ;;
    x86)         GOARCH=386;   CC=i686-linux-android$API-clang; GOARM= ;;
    *) echo "unknown ABI $ABI" >&2; exit 1 ;;
  esac
  mkdir -p "$OUT/$ABI"
  echo ">> libawg.so for $ABI"
  ( cd "$SRC" && \
    CGO_ENABLED=1 GOOS=android GOARCH=$GOARCH GOARM=$GOARM CC="$TC/$CC" \
    CGO_CFLAGS="-O2 -fstack-protector-strong -Wall -Werror=implicit-function-declaration" \
    CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,-soname=libawg.so -llog" \
    go build -trimpath -buildvcs=false -buildmode=c-shared -ldflags="-s -w -buildid=" \
      -o "$OUT/$ABI/libawg.so" . )
  rm -f "$OUT/$ABI/libawg.h"
done
