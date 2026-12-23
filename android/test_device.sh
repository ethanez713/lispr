#!/usr/bin/env bash
# Prints the adb serial of the phone the scripts here use: ANDROID_SERIAL, else the attached phone of the
# model that test.device.model in local.properties names, else the only one attached.
set -euo pipefail

[ -z "${ANDROID_SERIAL:-}" ] || { echo "$ANDROID_SERIAL"; exit 0; }
[ ! -f ~/android-tooling/env.sh ] || source ~/android-tooling/env.sh
# aconnect, where there is one, brings up wireless adb.
! command -v aconnect >/dev/null || aconnect >/dev/null 2>&1 || true

model="$(sed -n 's/^test\.device\.model=//p' "$(dirname "$0")/local.properties" 2>/dev/null || true)"
mapfile -t serials < <(adb devices -l | awk -v want="${model:+model:$model}" \
    '$2 == "device" && (want == "" || index($0 " ", want " ")) {print $1}')
if [ -n "$model" ] && [ "${#serials[@]}" -gt 1 ]; then serials=("${serials[0]}"); fi
case "${#serials[@]}" in
    0) echo "no ${model:-phone} attached" >&2; exit 1 ;;
    1) echo "${serials[0]}" ;;
    *) echo "several phones attached: set ANDROID_SERIAL or test.device.model in android/local.properties" >&2; exit 1 ;;
esac
