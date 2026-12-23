#!/usr/bin/env bash
# Creates and boots a headless emulator: e2e/emulator.sh <api level>
set -euo pipefail
API=${1:?api level}
IMAGE="system-images;android-$API;$([ "$API" -ge 31 ] && echo google_apis || echo default);x86_64"
BIN="$ANDROID_HOME/cmdline-tools/latest/bin"
LOG="${TMPDIR:-/tmp}/emulator.log"
# Both tools must agree on this folder; by default they don't when XDG_CONFIG_HOME is set.
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_AVD_HOME"
(yes || true) | "$BIN/sdkmanager" --install emulator platform-tools "$IMAGE" >/dev/null
echo no | "$BIN/avdmanager" create avd --force -n "e2e$API" -k "$IMAGE" -d pixel_2 >/dev/null
nohup "$ANDROID_HOME/emulator/emulator" -avd "e2e$API" -no-window -no-audio -no-boot-anim -no-snapshot \
  -no-metrics -gpu swiftshader_indirect -memory 4096 -cores 4 ${EMULATOR_ARGS:-} >"$LOG" 2>&1 </dev/null &
PID=$!
for i in $(seq 300); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  if [ "$i" = 300 ] || ! kill -0 $PID 2>/dev/null; then
    echo "the emulator did not start:"; tail -n 60 "$LOG"
    exit 1
  fi
  sleep 1
done
adb shell input keyevent 82 || true
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
echo "booted: Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $API)"
