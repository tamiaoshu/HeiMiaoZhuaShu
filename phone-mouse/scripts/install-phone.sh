#!/bin/bash
# 构建、安装并启动 iPhone 应用。签名由环境变量或本地 xcconfig 提供。
set -euo pipefail
cd "$(dirname "$0")/.."
DEVICE="${1:?请传 iPhone UDID，可用 xcrun devicectl list devices 查看}"
./scripts/build-phone.sh "$DEVICE"
APP=build/DerivedData/Build/Products/Debug-iphoneos/PhoneMouse.app
BUNDLE_ID=$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$APP/Info.plist")
xcrun devicectl device install app --device "$DEVICE" "$APP"
xcrun devicectl device process launch --device "$DEVICE" "$BUNDLE_ID"
