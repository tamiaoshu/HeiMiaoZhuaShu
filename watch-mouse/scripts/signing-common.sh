#!/bin/bash
# 仅由 Mac 构建脚本引用；指纹不是私钥，不把钥匙串内容写入仓库。
WATCHMOUSE_SIGNING_DIR="$HOME/Library/Application Support/WatchMouse/Signing"
WATCHMOUSE_IDENTITY_FILE="$WATCHMOUSE_SIGNING_DIR/identity.sha1"
WATCHMOUSE_CERT_NAME="WatchMouse Local Development"

watchmouse_load_identity() {
    if [[ ! -f "$WATCHMOUSE_IDENTITY_FILE" ]]; then
        echo "尚未配置固定签名，请先运行 ./scripts/setup-signing.sh。" >&2
        return 1
    fi
    WATCHMOUSE_IDENTITY=$(cat "$WATCHMOUSE_IDENTITY_FILE")
    if [[ ! "$WATCHMOUSE_IDENTITY" =~ ^[0-9A-F]{40}$ ]]; then
        echo "固定签名指纹格式无效，请恢复原配置；不会自动更换证书。" >&2
        return 1
    fi
    if [[ -n "${SIGN_IDENTITY:-}" && "$SIGN_IDENTITY" != "$WATCHMOUSE_IDENTITY" ]]; then
        echo "SIGN_IDENTITY 与固定证书不符，已停止，避免使现有授权失效。" >&2
        return 1
    fi
    if ! security find-identity -v -p codesigning | grep -Fq "$WATCHMOUSE_IDENTITY"; then
        echo "固定证书不可用：请解锁登录钥匙串或恢复原证书和私钥；不会退回临时签名。" >&2
        return 1
    fi
    WATCHMOUSE_REQUIREMENT="identifier \"local.watchmouse.mac\" and certificate leaf = H\"$WATCHMOUSE_IDENTITY\""
}

watchmouse_sign_app() {
    codesign --force --sign "$WATCHMOUSE_IDENTITY" --timestamp=none \
        --requirements "=designated => $WATCHMOUSE_REQUIREMENT" "$1"
    codesign --verify --strict --test-requirement "=$WATCHMOUSE_REQUIREMENT" "$1"
}
