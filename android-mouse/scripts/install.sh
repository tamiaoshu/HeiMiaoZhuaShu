#!/bin/bash
# 多台设备连接时传入序列号，避免把应用装错手机。
set -euo pipefail
source "$(dirname "$0")/env.sh"
DEVICE_ARGS=()
if [[ -n "${1:-}" ]]; then DEVICE_ARGS=(-s "$1"); fi
./scripts/build.sh
adb "${DEVICE_ARGS[@]}" install -r app/build/outputs/apk/debug/app-debug.apk
adb "${DEVICE_ARGS[@]}" shell am start -n local.wearshifter.androidmouse/.MainActivity
