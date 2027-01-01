#!/usr/bin/env bash
# Starts the R8-minified release twice from cold, then walks through its pages.
set -euo pipefail
python3 scripts/test_reliability.py
PKG=com.hfreebuds.app
adb install -r smoke-release.apk
for attempt in 1 2; do
  adb shell am force-stop "$PKG" || true
  adb logcat -c
  adb shell am start -W -n "$PKG/.MainActivity"
  sleep 5
  if ! adb shell pidof "$PKG" >/dev/null || adb logcat -d -b crash | grep -q "Process: $PKG"; then
    echo "::error::The minified release died on cold start $attempt"
    adb logcat -d -b crash | tail -80
    exit 1
  fi
done
python3 scripts/ui_tour.py "$PKG" scripts/ui_tour.txt
# The actual signed app must activate the shared Rust metadata scanner through its normal update check.
for attempt in $(seq 1 15); do
  if adb logcat -d -s N2K02Updater:I '*:S' | grep -Fq 'Rust metadata '; then break; fi
  sleep 3
done
adb logcat -d -s N2K02Updater:I '*:S' | grep -F 'Rust metadata '

# The page walk grants Bluetooth before the baseline; no physical earbuds are paired.
python3 scripts/reliability.py baseline "$PKG" ui-tour --component "$PKG/.MainActivity"
python3 scripts/reliability.py ui "$PKG" ui-tour --label Quit
python3 scripts/reliability.py quit "$PKG" ui-tour
