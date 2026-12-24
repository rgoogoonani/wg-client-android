# Emulator tests

The real app on real Android versions, against real WireGuard, AmneziaWG 1/2/3.1
and OpenVPN servers running on the emulator's host. The *Emulator* workflow runs
all of it on Android 8, 10, 13 and 16 for every push.
Started by hand (*Run workflow*), it can run only some tests on some versions.

| File | What it does |
| :- | :- |
| `servers.sh start <awg-testserver> <dir>` | Starts the VPN servers and the helper (needs root and `openvpn`); `stop <dir>` ends them |
| `host.py` | Helper on port 8099: tells which way a request came, blocks or restarts servers, serves subscriptions |
| `emulator.sh <api>` | Creates and boots a headless emulator |
| `run.sh <app apk> <test apk> <out dir>` | Runs everything; extra arguments go to `am instrument` (e.g. `-e class …VpnE2eTest#wireguard`) and run only that |
| `update.sh` | Part of `run.sh`: the app finds, downloads and installs a newer version of itself (a release build) |
| `anr.sh` | Part of `run.sh` when something failed: what the app was doing when Android said that it isn't responding |
| `device.sh` | Part of `run.sh`: restarting the phone, updating and killing the app, always-on VPN |

The tests are in `app/src/androidTest`. They decide by the address a request
arrives from: `203.0.113.10` stands for a site abroad, `2.144.0.10` for one in
Iran and `192.168.77.10` for a device at home (all are this machine), `10.9.x.2`
and `10.8.x.2` mean "came through that VPN".

    (cd native/awg && CGO_ENABLED=0 go build -o /tmp/awgsrv ./cmd/testserver)
    H=-PupdateHost=http://10.0.2.2:8099/updates
    ./gradlew :app:assembleRelease -PidSuffix=.debug -PversionName=1.0.1 -PversionCode=2 $H
    mkdir -p /tmp/e2e && cp app/build/outputs/apk/release/app-x86_64-release.apk /tmp/e2e/update.apk
    sudo e2e/servers.sh start /tmp/awgsrv /tmp/e2e
    e2e/emulator.sh 33
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest $H
    e2e/run.sh app/build/outputs/apk/debug/app-x86_64-debug.apk \
      app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk /tmp/results
