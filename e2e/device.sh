#!/usr/bin/env bash
# What only happens outside a test process: the phone restarts, the app is
# updated or killed while connected, always-on VPN with "block without VPN".
#   e2e/device.sh <app apk> <out dir>
set -uo pipefail
APK=${1:?app apk}; OUT=$(mkdir -p "${2:?out dir}" && cd "$2" && pwd)
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.rgoogoonani.wgclient.debug
ABROAD=203.0.113.10
FAILED=0

who() { adb shell sh /data/local/tmp/who.sh $ABROAD 2>/dev/null | tr -d '\r'; }
prepare() {
  for _ in 1 2; do
    adb wait-for-device
    adb shell am instrument -w -r -e e2eHost 10.0.2.2 \
      -e class "io.github.rgoogoonani.wgclient.DeviceSetupE2eTest#$1" \
      $PKG.test/androidx.test.runner.AndroidJUnitRunner >"$OUT/device-$1.txt" 2>&1
    # A test that ran ends with a code, also when it failed or crashed. Without one adb lost the phone.
    grep -q "^INSTRUMENTATION_CODE" "$OUT/device-$1.txt" && break
    echo "        adb lost the phone: $(tail -n 1 "$OUT/device-$1.txt")"
  done
  python3 "$HERE/summary.py" "$OUT/device-$1.txt" >/dev/null || { echo "FAILED  preparing $1"; FAILED=1; }
  # An instrumented app is force-stopped afterwards; opening it once makes it a normal app again.
  adb shell am start -W -n $PKG/io.github.rgoogoonani.wgclient.ui.MainActivity >/dev/null
  sleep 4
}
reboot() {
  # Settings reach the disk a few seconds after they are made.
  sleep 5
  adb shell sync
  adb reboot
  sleep 5
  for _ in $(seq 240); do
    [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && return
    sleep 1
  done
}
# expect <what> <address prefix> <seconds>
expect() {
  local got="" end=$((SECONDS + $3))
  while [ $SECONDS -lt $end ]; do
    got=$(who)
    case "$got" in "$2"*) echo "passed  $1"; return;; esac
    sleep 1
  done
  echo "FAILED  $1: requests arrive from '${got:-nowhere}', not $2*"
  # What the app and the system said about it.
  adb logcat -d | grep -E "GreenPing|(ActivityManager|ActivityTaskManager|Vpn|AndroidRuntime).*" \
    | grep -E "GreenPing|wgclient|Vpn|lockdown|Exception" | grep -vE "SystemServerTiming| engine D .*(bind|Starting|Tunnel)" | tail -45 | cut -c1-260 | sed 's/^/        /'
  adb shell dumpsys activity services $PKG | grep -vE "^ *$" | head -45 | cut -c1-220 | sed 's/^/        services: /'
  adb shell dumpsys activity exit-info $PKG 2>/dev/null | head -30 | cut -c1-220 | sed 's/^/        exits: /'
  FAILED=1
}
kill_app() { adb shell run-as $PKG kill -9 "$(adb shell pidof $PKG | tr -d '\r')"; }

adb logcat -c
prepare connectAtStartup
reboot
expect "connects when the phone starts" 10.9.1. 120
adb install -r -t "$APK" >/dev/null
expect "reconnects after an app update" 10.9.1. 60
kill_app
sleep 1
expect "reconnects after the app was killed" 10.9.1. 90
adb logcat -d >"$OUT/logcat-boot.txt"

prepare alwaysOnOnly
adb shell settings put secure always_on_vpn_app $PKG
adb shell settings put secure always_on_vpn_lockdown 1
reboot
expect "always-on VPN starts with the phone" 10.8.1. 120
kill_app
LEAK=""
for _ in $(seq 12); do [ "$(who)" = $ABROAD ] && LEAK=yes; done
if [ -z "$LEAK" ]; then echo "passed  nothing leaves the phone without the VPN"; else echo "FAILED  traffic left the phone without the VPN"; FAILED=1; fi
expect "always-on VPN comes back after a crash" 10.8.1. 90
adb shell settings delete secure always_on_vpn_app >/dev/null
adb shell settings delete secure always_on_vpn_lockdown >/dev/null
adb logcat -d >"$OUT/logcat-alwayson.txt"
# Until then Android starts the always-on VPN again after every update of the app.
reboot
exit $FAILED
