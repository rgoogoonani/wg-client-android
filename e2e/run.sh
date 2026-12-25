#!/usr/bin/env bash
# Runs the emulator tests on the connected device or emulator. The servers of
# e2e/servers.sh must be up on this machine.
#   e2e/run.sh <app apk> <test apk> <out dir> [am instrument options...]
set -uo pipefail
APP=${1:?app apk}; TEST=${2:?test apk}; OUT=$(mkdir -p "${3:?out dir}" && cd "$3" && pwd); shift 3
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.rgoogoonani.wgclient.debug
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
T=io.github.rgoogoonani.wgclient
adb wait-for-device
adb install -r -t "$APP" >/dev/null && adb install -r -t "$TEST" >/dev/null || exit 1
adb push "$HERE/who.sh" /data/local/tmp/who.sh >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb logcat -G 16M; adb logcat -c

# instrument <name> [options...]
instrument() {
  local name=$1; shift
  adb shell am instrument -w -r -e e2eHost 10.0.2.2 "$@" $RUNNER >"$OUT/$name.txt" 2>&1
  python3 "$HERE/summary.py" "$OUT/$name.txt"
}

STATUS=0
if [ $# -gt 0 ]; then
  instrument tests "$@" || STATUS=1
else
  # The window first: on a fresh install Android still asks for the VPN.
  instrument ui -e class $T.UiE2eTest || STATUS=1
  adb logcat -d >"$OUT/logcat-ui.txt"; adb logcat -c
  instrument vpn -e class $T.VpnE2eTest || STATUS=1
  adb logcat -d >"$OUT/logcat-vpn.txt"; adb logcat -c
  instrument features -e class $T.FeaturesE2eTest || STATUS=1
fi
adb logcat -d >"$OUT/logcat.txt"
adb pull /data/local/tmp/shots "$OUT/shots" >/dev/null 2>&1
[ $# -gt 0 ] || "$HERE/device.sh" "$APP" "$OUT" || STATUS=1
# Last: it leaves the newer version installed.
[ $# -gt 0 ] || "$HERE/update.sh" "$OUT" || STATUS=1
[ $STATUS = 0 ] || "$HERE/anr.sh" "$OUT"
exit $STATUS
