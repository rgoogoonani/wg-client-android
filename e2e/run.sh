#!/usr/bin/env bash
# Runs the emulator tests on the connected device or emulator. The servers of
# e2e/servers.sh must be up on this machine.
#   e2e/run.sh <app apk> <test apk> <out dir> [am instrument options...]
set -uo pipefail
APP=${1:?app apk}; TEST=${2:?test apk}; OUT=$(mkdir -p "${3:?out dir}" && cd "$3" && pwd); shift 3
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.rgoogoonani.wgclient.debug
adb wait-for-device
adb install -r -t -g "$APP" >/dev/null && adb install -r -t "$TEST" >/dev/null || exit 1
adb push "$HERE/who.sh" /data/local/tmp/who.sh >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb logcat -G 16M; adb logcat -c
adb shell am instrument -w -r -e e2eHost 10.0.2.2 "$@" \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner >"$OUT/instrument.txt" 2>&1
adb logcat -d >"$OUT/logcat.txt"
python3 "$HERE/summary.py" "$OUT/instrument.txt"
