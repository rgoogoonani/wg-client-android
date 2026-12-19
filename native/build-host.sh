#!/usr/bin/env bash
# Builds libawg.so for this Linux machine plus the AmneziaWG test server, so
# the app's JVM tests can call the real engine through JNI.
# Output: build/host/libawg.so and build/host/awg-testserver.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/build/host"
mkdir -p "$OUT"
JDK="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
cd "$ROOT/native/awg"
CGO_ENABLED=1 CGO_CFLAGS="-O2 -I$JDK/include -I$JDK/include/linux" \
  go build -trimpath -buildvcs=false -buildmode=c-shared -o "$OUT/libawg.so" .
rm -f "$OUT/libawg.h"
go build -trimpath -buildvcs=false -o "$OUT/awg-testserver" ./cmd/testserver
echo "host engine: $OUT"
