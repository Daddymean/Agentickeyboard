#!/usr/bin/env bash
# Runs only in a newly created loopback-only network namespace.
set -euo pipefail
: "${ANDROID_SDK_ROOT:?}" "${ANDROID_AVD_HOME:?}" "${QA_ARCHIVE:?}" "${QA_APK:?}" "${QA_FIXTURE:?}" "${QA_PYTHON:?}"
[[ "$(ls /sys/class/net | paste -sd, -)" == lo ]] || { echo 'Network isolation missing'; exit 1; }
adb="$ANDROID_SDK_ROOT/platform-tools/adb"
emu="$ANDROID_SDK_ROOT/emulator/emulator"
"$adb" start-server >/dev/null
"$emu" -avd keyboard-lab -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot -wipe-data -gpu swiftshader_indirect -no-metrics >/dev/null 2>&1 &
pid=$!
cleanup() { kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; "$adb" kill-server >/dev/null 2>&1 || true; }
trap cleanup EXIT
for ((i=0;i<90;i++)); do
  kill -0 "$pid" 2>/dev/null || { echo 'Emulator exited before boot'; exit 1; }
  if [[ "$("$adb" devices | awk 'NR>1 && NF {print $1,$2}')" == 'emulator-5554 device' ]] && [[ "$(timeout 5 "$adb" -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then
    "$adb" -s emulator-5554 shell wm dismiss-keyguard >/dev/null
    status=0
    "$QA_PYTHON" tools/qa-keyboard/keyboard_lab.py --archive "$QA_ARCHIVE" --apk "$QA_APK" --fixture "$QA_FIXTURE" --adb "$adb" || status=$?
    exit "$status"
  fi
  sleep 2
done
echo 'Emulator boot timed out'
exit 1
