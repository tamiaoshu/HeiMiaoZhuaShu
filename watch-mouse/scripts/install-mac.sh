#!/bin/bash
# 一键配置固定签名、构建、安装与启动。辅助功能首次授权仍由用户在系统界面确认。
set -euo pipefail
cd "$(dirname "$0")/.."
./scripts/setup-signing.sh
WATCHMOUSE_ARCH="${WATCHMOUSE_ARCH:-$(uname -m)}" ./scripts/build-app.sh
source ./scripts/signing-common.sh
watchmouse_load_identity
APP=/Applications/黑喵抓鼠.app
# 历次旧名称的安装位置都需要迁移，避免同时运行两个接收器。
INSTALL_PATHS=("$APP" "/Applications/黑喵的小鼠.app" "/Applications/灵匣鼠标.app" "/Applications/WatchMouse.app" "$HOME/Applications/WatchMouse.app")
BACKUPS="$HOME/Library/Application Support/WatchMouse/Backups"
for candidate in "${INSTALL_PATHS[@]}"; do
    if [[ -e "$candidate" && "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$candidate/Contents/Info.plist")" != local.watchmouse.mac ]]; then
        echo "目标位置存在其他应用，已停止：$candidate" >&2
        exit 1
    fi
done
# 在 /Applications 内预备完整的新副本，校验通过后再停旧进程。
TASK_INSTALL_STAGE=$(mktemp -d /Applications/.WatchMouse-install.XXXXXX)
trap 'rm -rf "$TASK_INSTALL_STAGE"' EXIT
ditto "build/${APP##*/}" "$TASK_INSTALL_STAGE/${APP##*/}"
codesign --verify --strict --test-requirement "=$WATCHMOUSE_REQUIREMENT" "$TASK_INSTALL_STAGE/${APP##*/}"
# SIGTERM 走原有松键清理，不强杀持有鼠标键的进程。
if pgrep -x WatchMouse >/dev/null; then
    pkill -TERM -x WatchMouse
    for ((attempt=0; attempt<50; attempt++)); do
        if ! pgrep -x WatchMouse >/dev/null; then break; fi
        sleep 0.1
    done
    if pgrep -x WatchMouse >/dev/null; then
        echo "旧应用未正常退出，已停止安装，请从菜单退出后重试。" >&2
        exit 1
    fi
fi
mkdir -p "$BACKUPS"
# 旧副本压缩留存，避免两个 .app 同时被误启动。
for candidate in "${INSTALL_PATHS[@]}"; do
    if [[ -d "$candidate" ]]; then
        TASK_BACKUP=$(mktemp "$BACKUPS/WatchMouse.XXXXXX")
        ditto -c -k --sequesterRsrc --keepParent "$candidate" "$TASK_BACKUP.zip"
        rm "$TASK_BACKUP"
        rm -rf "$candidate"
    fi
done
mv "$TASK_INSTALL_STAGE/${APP##*/}" "$APP"
codesign --verify --strict --test-requirement "=$WATCHMOUSE_REQUIREMENT" "$APP"
open "$APP"
echo "已安装并启动：$APP"
echo "首次请在辅助功能中移除旧条目，添加这份应用并开启权限，再从菜单开启控制光标。"
echo "后续请始终用本脚本重建更新，原证书缺失时脚本会停止。"
