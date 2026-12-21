#!/bin/bash
# 蓝牙权限要求 Info.plist 里有 NSBluetoothAlwaysUsageDescription，所以必须打成 .app 运行。
set -euo pipefail

cd "$(dirname "$0")/.."
source ./scripts/signing-common.sh
watchmouse_load_identity
# 分发包默认兼容两种芯片。本机安装只编译当前架构，避免重复携带整套程序。
case "${WATCHMOUSE_ARCH:-universal}" in
    universal) BUILD_ARGS=(-c release --arch arm64 --arch x86_64) ;;
    arm64|x86_64) BUILD_ARGS=(-c release --arch "$WATCHMOUSE_ARCH" -Xswiftc -Osize) ;;
    *) echo "不支持的 Mac 架构" >&2; exit 1 ;;
esac
swift build "${BUILD_ARGS[@]}" --product WatchMouseMac

APP=build/黑喵抓鼠.app
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
# 主图保留透明留白，菜单栏单独使用矢量模板。
ICONSET=build/AppIcon.iconset
mkdir -p "$ICONSET"
swift scripts/build-icon.swift Resources/AppIcon.png "$ICONSET"
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
cp Resources/MenuBarTemplate.svg "$APP/Contents/Resources/"
cp "$(swift build "${BUILD_ARGS[@]}" --show-bin-path)/WatchMouseMac" "$APP/Contents/MacOS/WatchMouse"
if [[ "${WATCHMOUSE_ARCH:-universal}" != universal ]]; then
    xcrun strip -x "$APP/Contents/MacOS/WatchMouse"
fi
# 可显式指定递增的构建号；变更构建内容时签名身份仍保持固定。
BUILD_NUMBER="${WATCHMOUSE_BUILD_NUMBER:-45}"
if [[ ! "$BUILD_NUMBER" =~ ^[0-9]{1,4}$ ]]; then
    echo "WATCHMOUSE_BUILD_NUMBER 必须为 1–4 位数字。" >&2
    exit 1
fi
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleExecutable</key><string>WatchMouse</string>
    <key>CFBundleIdentifier</key><string>local.watchmouse.mac</string>
    <key>CFBundleName</key><string>黑喵抓鼠</string>
    <key>CFBundleDisplayName</key><string>黑喵抓鼠</string>
    <key>CFBundleIconFile</key><string>AppIcon.icns</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleShortVersionString</key><string>1.9.2</string>
    <key>CFBundleVersion</key><string>$BUILD_NUMBER</string>
    <key>LSMinimumSystemVersion</key><string>14.0</string>
    <key>LSUIElement</key><true/>
    <key>NSLocalNetworkUsageDescription</key><string>仅与已配对的手机在局域网内传输鼠标动作，降低无线控制延迟。</string>
    <key>NSBluetoothAlwaysUsageDescription</key><string>接收 Watch 或安卓手机发来的鼠标输入，用来移动光标。</string>
</dict>
</plist>
PLIST
# 固定 Bundle ID + 证书指纹，不把随构建变化的 cdhash 用作授权身份。
watchmouse_sign_app "$APP"
echo "$PWD/$APP"
