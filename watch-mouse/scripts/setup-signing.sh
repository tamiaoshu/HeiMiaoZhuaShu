#!/bin/bash
# 本机一次性配置。后续只复用原身份；不生成临时签名或自动轮换证书。
set -euo pipefail
source "$(dirname "$0")/signing-common.sh"
umask 077
if [[ -f "$WATCHMOUSE_IDENTITY_FILE" ]]; then
    watchmouse_load_identity
    echo "已复用固定签名：$WATCHMOUSE_IDENTITY"
    exit 0
fi
if security find-certificate -c "$WATCHMOUSE_CERT_NAME" >/dev/null 2>&1; then
    echo "钥匙串已有同名证书，但指纹配置缺失。请恢复原 identity.sha1，避免换证书导致重新授权。" >&2
    exit 1
fi
mkdir -p "$WATCHMOUSE_SIGNING_DIR"
# 敏感临时材料只放在权限为 700 的目录；退出时删除，不保存私钥副本。
TASK_SIGNING_TMP=$(mktemp -d "$WATCHMOUSE_SIGNING_DIR/.setup.XXXXXX")
trap 'rm -rf "$TASK_SIGNING_TMP"' EXIT
cat > "$TASK_SIGNING_TMP/certificate.cnf" <<CONF
[req]
prompt = no
distinguished_name = subject
x509_extensions = signing
[subject]
CN = $WATCHMOUSE_CERT_NAME
[signing]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature
extendedKeyUsage = codeSigning
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid
CONF
openssl req -new -newkey rsa:2048 -x509 -sha256 -days 3650 -nodes \
    -config "$TASK_SIGNING_TMP/certificate.cnf" \
    -keyout "$TASK_SIGNING_TMP/private.pem" -out "$TASK_SIGNING_TMP/certificate.pem" 2>/dev/null
openssl rand -base64 32 > "$TASK_SIGNING_TMP/password"
openssl pkcs12 -export -name "$WATCHMOUSE_CERT_NAME" \
    -inkey "$TASK_SIGNING_TMP/private.pem" -in "$TASK_SIGNING_TMP/certificate.pem" \
    -out "$TASK_SIGNING_TMP/identity.p12" -passout "file:$TASK_SIGNING_TMP/password"
TASK_SIGNING_KEYCHAIN=$(security default-keychain -d user | sed -E 's/^[[:space:]]*"(.*)"$/\1/')
# 只允许 codesign 使用私钥；不开放给所有应用。系统可能要求用户确认钥匙串访问。
security import "$TASK_SIGNING_TMP/identity.p12" -k "$TASK_SIGNING_KEYCHAIN" \
    -P "$(cat "$TASK_SIGNING_TMP/password")" -T /usr/bin/codesign
# 仅在当前用户域为代码签名建立信任，不修改系统根证书或 TLS 信任。
security add-trusted-cert -r trustRoot -p codeSign -k "$TASK_SIGNING_KEYCHAIN" "$TASK_SIGNING_TMP/certificate.pem"
openssl x509 -in "$TASK_SIGNING_TMP/certificate.pem" -noout -fingerprint -sha1 \
    | sed 's/.*=//; s/://g' > "$WATCHMOUSE_IDENTITY_FILE"
cp "$TASK_SIGNING_TMP/certificate.pem" "$WATCHMOUSE_SIGNING_DIR/certificate.pem"
watchmouse_load_identity
echo "固定代码签名已配置：$WATCHMOUSE_IDENTITY"
echo "请保留登录钥匙串内的原证书和私钥，以及 ${WATCHMOUSE_IDENTITY_FILE}。"
