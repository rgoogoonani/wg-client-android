#!/usr/bin/env bash
# Builds the OpenVPN 2.7 executable for Android, packaged as libovpnexec.so
# (an executable must live in the app's native library dir to be runnable).
#
#   ANDROID_NDK_HOME=/path/to/ndk native/build-openvpn.sh [abi ...]
#
# Static deps: OpenSSL 3.5 (legacy provider built in for BF/DES profiles),
# LZ4, LZO. Sources are verified by SHA-256 before use.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
API=26
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(arm64-v8a armeabi-v7a x86_64 x86)
NDK="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
WORK="${OVPN_WORK:-$ROOT/build/ovpn}"
DL="${OVPN_DL:-$WORK/dl}"
OUT="$ROOT/app/src/main/jniLibs"
JOBS="$(nproc)"

POOL=https://archive.ubuntu.com/ubuntu/pool/main
SOURCES=(
  "openssl-3.5.5|$POOL/o/openssl/openssl_3.5.5.orig.tar.gz|b28c91532a8b65a1f983b4c28b7488174e4a01008e29ce8e69bd789f28bc2a89"
  "lz4-1.10.0|$POOL/l/lz4/lz4_1.10.0.orig.tar.gz|537512904744b35e232912055ccf8ec66d768639ff3abe5788d90d792ec5f48b"
  "lzo-2.10|$POOL/l/lzo2/lzo2_2.10.orig.tar.gz|c0f892943208266f9b6543b3ae308fab6284c5c90e627931446fb49b4221a072"
  "openvpn-2.7.10|$POOL/o/openvpn/openvpn_2.7.10.orig.tar.gz|0584613ade97a5ab67bf3e7b99feaaf6a70d50f8a2600a66cc32ed2458d64d63"
)

fetch() { # name url sha -> extracted dir in $WORK/src/name
  local name=$1 url=$2 sha=$3 file="$DL/$(basename "$2")"
  mkdir -p "$DL" "$WORK/src"
  if [ ! -f "$file" ] || ! echo "$sha  $file" | sha256sum -c --quiet - 2>/dev/null; then
    curl -fsSL --retry 4 -o "$file.part" "$url"
    mv "$file.part" "$file"
  fi
  echo "$sha  $file" | sha256sum -c --quiet -
  if [ ! -d "$WORK/src/$name" ]; then
    mkdir -p "$WORK/src/.x" && tar -xzf "$file" -C "$WORK/src/.x"
    mv "$WORK/src/.x/$name" "$WORK/src/$name" && rmdir "$WORK/src/.x"
  fi
}

for s in "${SOURCES[@]}"; do IFS='|' read -r n u h <<<"$s"; fetch "$n" "$u" "$h"; done

triple() {
  case $1 in
    arm64-v8a) echo aarch64-linux-android ;;
    armeabi-v7a) echo armv7a-linux-androideabi ;;
    x86_64) echo x86_64-linux-android ;;
    x86) echo i686-linux-android ;;
  esac
}
ossl_target() {
  case $1 in
    arm64-v8a) echo android-arm64 ;;
    armeabi-v7a) echo android-arm ;;
    x86_64) echo android-x86_64 ;;
    x86) echo android-x86 ;;
  esac
}

for ABI in "${ABIS[@]}"; do
  T="$(triple "$ABI")"
  [ -n "$T" ] || { echo "unknown ABI $ABI" >&2; exit 1; }
  P="$WORK/prefix/$ABI"
  B="$WORK/build/$ABI"
  rm -rf "$B" && mkdir -p "$B" "$P"
  export PATH="$TC/bin:$PATH"
  CC="$TC/bin/${T}${API}-clang"
  AR="$TC/bin/llvm-ar"
  RANLIB="$TC/bin/llvm-ranlib"
  CFLAGS="-O2 -fPIC -fstack-protector-strong -D_FORTIFY_SOURCE=2"

  echo "== $ABI: lz4"
  cp -r "$WORK/src/lz4-1.10.0" "$B/lz4"
  make -s -C "$B/lz4/lib" liblz4.a CC="$CC" AR="$AR" CFLAGS="$CFLAGS" -j"$JOBS"
  mkdir -p "$P/include" "$P/lib/pkgconfig"
  cp "$B/lz4/lib/liblz4.a" "$P/lib/" && cp "$B/lz4/lib/"lz4*.h "$P/include/"
  cat >"$P/lib/pkgconfig/liblz4.pc" <<EOF
prefix=$P
libdir=\${prefix}/lib
includedir=\${prefix}/include
Name: lz4
Description: LZ4
Version: 1.10.0
Libs: -L\${libdir} -llz4
Cflags: -I\${includedir}
EOF

  echo "== $ABI: lzo"
  cp -r "$WORK/src/lzo-2.10" "$B/lzo"
  (cd "$B/lzo" && ./configure -q --host="$T" --prefix="$P" --disable-shared --enable-static \
      CC="$CC" AR="$AR" RANLIB="$RANLIB" CFLAGS="$CFLAGS" >/dev/null && make -s -j"$JOBS" >/dev/null && make -s install >/dev/null)

  echo "== $ABI: openssl"
  cp -r "$WORK/src/openssl-3.5.5" "$B/openssl"
  (cd "$B/openssl" && ANDROID_NDK_ROOT="$NDK" ./Configure "$(ossl_target "$ABI")" \
      no-shared no-module no-tests no-docs no-apps no-ui-console no-engine no-comp \
      -D__ANDROID_API__=$API --prefix="$P" --libdir=lib -O2 -fPIC >/dev/null \
    && ANDROID_NDK_ROOT="$NDK" make -s -j"$JOBS" build_libs >/dev/null \
    && make -s install_dev >/dev/null)

  echo "== $ABI: openvpn"
  PKG_CONFIG_LIBDIR="$P/lib/pkgconfig" PKG_CONFIG_PATH="" cmake -S "$WORK/src/openvpn-2.7.10" -B "$B/openvpn" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=$API \
    -DCMAKE_BUILD_TYPE=Release \
    -DUNSUPPORTED_BUILDS=ON -DENABLE_PKCS11=OFF -DUSE_WERROR=OFF -DBUILD_TESTING=OFF \
    -DOPENSSL_ROOT_DIR="$P" -DOPENSSL_USE_STATIC_LIBS=ON \
    -DCMAKE_FIND_ROOT_PATH="$P" \
    -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,--build-id=none" >"$B/cmake.log" 2>&1 \
    || { tail -40 "$B/cmake.log"; exit 1; }
  PKG_CONFIG_LIBDIR="$P/lib/pkgconfig" cmake --build "$B/openvpn" --target openvpn -j"$JOBS" >"$B/build.log" 2>&1 \
    || { tail -60 "$B/build.log"; exit 1; }

  mkdir -p "$OUT/$ABI"
  "$TC/bin/llvm-strip" -o "$OUT/$ABI/libovpnexec.so" "$B/openvpn/openvpn"
  echo "   -> $OUT/$ABI/libovpnexec.so ($(du -h "$OUT/$ABI/libovpnexec.so" | cut -f1))"
done
