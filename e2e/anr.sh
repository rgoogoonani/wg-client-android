#!/usr/bin/env bash
# Prints why Android said that the app isn't responding: what its main thread
# and the one that draws were doing, from the traces Android keeps. Prints
# nothing when it never did.
#   e2e/anr.sh <out dir>
set -uo pipefail
OUT=${1:?out dir}
adb root >/dev/null 2>&1; sleep 2; adb wait-for-device
for f in $(adb shell ls /data/anr 2>/dev/null | tr -d '\r'); do
  adb pull "/data/anr/$f" "$OUT/$f.txt" >/dev/null 2>&1
  grep -q "Cmd line: io.github.rgoogoonani.wgclient" "$OUT/$f.txt" || continue
  echo "        $f: $(grep -m1 "^Subject:" "$OUT/$f.txt")"
  # Only the app's own part: the file holds other processes too.
  for thread in main RenderThread; do
    awk -v t="^\"$thread\"" '/^Cmd line: /{app = /wgclient/} app && $0 ~ t {p = 1} p && /^$/{exit} p' "$OUT/$f.txt" \
      | grep -vE "libart.so|^  \\|" | head -30 | cut -c1-200 | sed 's/^/        /'
  done
done
