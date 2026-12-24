#!/usr/bin/env bash
# The app updates itself: it finds a newer version, downloads it and hands it
# to Android's installer. The newer version is a release build (minified), so
# this is also where that kind of build connects for real.
#   e2e/update.sh <out dir>
set -uo pipefail
OUT=$(mkdir -p "${1:?out dir}" && cd "$1" && pwd)
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.rgoogoonani.wgclient.debug
MAIN=$PKG/io.github.rgoogoonani.wgclient.ui.MainActivity
FAILED=0

mode() { curl -fs --noproxy '*' "http://127.0.0.1:8099/updates?mode=$1" >/dev/null; }
version() { adb shell dumpsys package $PKG | grep -m1 -oE 'versionName=[^ ]+' | tr -d '\r' | cut -d= -f2; }
# tap <seconds> <text>...: the first of the texts that shows up (Android's buttons differ between versions).
tap() {
  local end=$((SECONDS + $1)) at; shift
  while [ $SECONDS -lt $end ]; do
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    at=$(adb exec-out cat /data/local/tmp/ui.xml | python3 "$HERE/find.py" "$@") && { adb shell input tap $at; return 0; }
    sleep 1
  done
  adb exec-out cat /data/local/tmp/ui.xml >"$OUT/update-missing.xml"
  adb exec-out screencap -p >"$OUT/update-missing.png"
  echo "        not on the screen: $*; there is: $(python3 "$HERE/find.py" <"$OUT/update-missing.xml")"
  return 1
}
check() { # what, command...
  local what=$1; shift
  if "$@"; then echo "passed  $what"; else echo "FAILED  $what"; FAILED=1; return 1; fi
}
wait_for() { # seconds, command...
  local end=$((SECONDS + $1)); shift
  until "$@"; do [ $SECONDS -lt $end ] || return 1; sleep 1; done
}
is_new() { [ "$(version)" = 1.0.1 ]; }
through_vpn() { case "$(adb shell sh /data/local/tmp/who.sh 203.0.113.10 | tr -d '\r')" in 10.9.1.*) ;; *) return 1;; esac; }

# The phone has just restarted (device.sh). While it is still busy with that, drawing the first
# window in software can take longer than the 5 seconds Android allows.
wait_for 90 sh -c '[ "$(adb shell cat /proc/loadavg | cut -d. -f1)" -lt 4 ]' || echo "        the phone is still busy"
adb logcat -c
adb shell am instrument -w -r -e e2eHost 10.0.2.2 -e class "io.github.rgoogoonani.wgclient.DeviceSetupE2eTest#readyForAnUpdate" \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner >"$OUT/device-readyForAnUpdate.txt" 2>&1
mode ok
adb shell am start -W -n $MAIN >/dev/null
sleep 8 # The check comes 5 seconds after the window.
adb shell am start -W -n $MAIN -a io.github.rgoogoonani.wgclient.UPDATE >/dev/null
check "the new version is offered" tap 60 "دانلود و نصب" "Download and install"
# Android asks once whether this app may install others.
if tap 20 "Settings" "SETTINGS"; then
  # Up to Android 10 the installer only goes on when the switch itself was used.
  check "Android lets the app install others" tap 30 "Allow from this source"
  for _ in $(seq 5); do
    sleep 2
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    adb exec-out cat /data/local/tmp/ui.xml | python3 "$HERE/find.py" "Allow from this source" >/dev/null || break
    adb shell input keyevent BACK
  done
else
  echo "        Android did not ask about installing apps"
fi
check "Android's installer asks" tap 60 "Update" "UPDATE" "Install" "INSTALL"
check "the app has updated itself" wait_for 90 is_new || adb logcat -d | grep -iE "PackageInstaller|PackageManager|GreenPing" | tail -30 | cut -c1-220 | sed 's/^/        /'
mode none
# The VPN was off before the update, so it stays off.
sleep 5
check "the VPN stays off" [ "$(adb shell sh /data/local/tmp/who.sh 203.0.113.10 | tr -d '\r')" = 203.0.113.10 ]
adb shell am start -W -n $MAIN >/dev/null
# The button is only there while there is a config.
check "the config is still there" tap 30 "اتصال" "Connect"
check "the new build connects" wait_for 60 through_vpn
adb logcat -d >"$OUT/logcat-update.txt"
[ $FAILED = 0 ] || grep -E "GreenPing|AndroidRuntime" "$OUT/logcat-update.txt" | tail -40 | cut -c1-240 | sed 's/^/        /'
exit $FAILED
