#!/bin/bash
# 构建真机应用；传 UDID 指定设备，--unsigned 仅验证 iOS 编译。
set -euo pipefail
cd "$(dirname "$0")/.."

DESTINATION="generic/platform=iOS"
SIGN_ARGS=()
if [[ "${1:-}" == "--unsigned" ]]; then
  SIGN_ARGS+=(CODE_SIGNING_ALLOWED=NO)
else
  if [[ -n "${1:-}" ]]; then DESTINATION="id=$1"; fi
  TEAM="${DEVELOPMENT_TEAM:-}"
  if [[ -f signing.local.xcconfig ]]; then
    SIGN_ARGS+=(-xcconfig signing.local.xcconfig)
    if [[ -z "$TEAM" ]]; then
      TEAM=$(sed -nE 's/^[[:space:]]*DEVELOPMENT_TEAM[[:space:]]*=[[:space:]]*([A-Z0-9]+).*/\1/p' signing.local.xcconfig | tail -1)
    fi
  fi
  if [[ ! "$TEAM" =~ ^[A-Z0-9]{10}$ || "$TEAM" == "YOURTEAMID" ]]; then
    echo "请设置 DEVELOPMENT_TEAM 环境变量，或复制 signing.example.xcconfig 为 signing.local.xcconfig 并填写自己的团队 ID。" >&2
    exit 1
  fi
  SIGN_ARGS+=("DEVELOPMENT_TEAM=$TEAM" -allowProvisioningUpdates -allowProvisioningDeviceRegistration)
fi
if [[ -n "${PHONE_MOUSE_BUNDLE_ID:-}" ]]; then
  SIGN_ARGS+=("PRODUCT_BUNDLE_IDENTIFIER=$PHONE_MOUSE_BUNDLE_ID")
fi

xcodegen generate
xcodebuild -project PhoneMouse.xcodeproj -scheme PhoneMouse -configuration Debug \
  -destination "$DESTINATION" -derivedDataPath build/DerivedData "${SIGN_ARGS[@]}" build
