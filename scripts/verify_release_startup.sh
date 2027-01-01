#!/usr/bin/env bash
# Starts the R8-minified release twice from cold, then walks through its pages.
set -euo pipefail
python3 scripts/test_reliability.py
python3 scripts/test_updater_external_gate.py
PKG=com.hfreebuds.app
# Manual-only host must not inherit any auto-install capability from the
# library. Read the actual signed merged manifest, not only source XML.
bt="$(ls -d "${ANDROID_HOME:-$ANDROID_SDK_ROOT}"/build-tools/* | sort -V | tail -1)"
"$bt/aapt2" dump xmltree smoke-release.apk --file AndroidManifest.xml > /tmp/hfreebuds-manifest.txt
if grep -Eq 'android.permission.POST_NOTIFICATIONS|moe.shizuku.manager.permission.API_V23|moe.shizuku.client.V3_SUPPORT|rikka.shizuku.ShizukuProvider' /tmp/hfreebuds-manifest.txt; then
  echo "Unexpected inherited auto-install capability in manual HFreebuds host"; exit 1
fi
adb install -r smoke-release.apk
adb install -r smoke-probe.apk
badging=$("$bt/aapt2" dump badging smoke-release.apk)
expected_name=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<< "$badging")
expected_code=$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<< "$badging")
test -n "$expected_name"; test -n "$expected_code"
mkdir -p ui-tour
adb shell am instrument -w -r -e expectedVersionName "$expected_name" -e expectedVersionCode "$expected_code" \
  com.hfreebuds.app.nativeverify/com.hfreebuds.app.nativeverify.NativeProbe | tee ui-tour/native-signed.txt
grep -F 'NATIVE_ASSERTIONS_PASSED' ui-tour/native-signed.txt
grep -F 'NATIVE_UPDATER_ASSERTIONS_PASSED' ui-tour/native-signed.txt
grep -F 'INSTRUMENTATION_CODE: -1' ui-tour/native-signed.txt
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
# A reachable GitHub endpoint must still exercise the actual UI array scanner.
# The already-tested signed target parser is mandatory even if the disposable
# runner reports one of the specific external failures below.
if [[ -f ui-tour/updater-external-unavailable.txt ]]; then
  grep -F 'NATIVE_UPDATER_ASSERTIONS_PASSED' ui-tour/native-signed.txt
  cat ui-tour/updater-external-unavailable.txt
else
  adb logcat -d -s N2K02Updater:I '*:S' | grep -F 'Rust metadata array scan active'
fi

# The page walk grants Bluetooth before the baseline; no physical earbuds are paired.
python3 scripts/reliability.py baseline "$PKG" ui-tour --component "$PKG/.MainActivity"
python3 scripts/reliability.py ui "$PKG" ui-tour --label Quit
python3 scripts/reliability.py quit "$PKG" ui-tour
