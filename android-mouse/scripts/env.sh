#!/bin/bash
# 只设置本次构建进程，不修改系统 Java、shell 配置或其他项目。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# 终端可能预设 JAVA_HOME=Java 8，不能只判断变量是否为空。
JAVA_MAJOR=""
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
  JAVA_MAJOR=$("$JAVA_HOME/bin/java" -version 2>&1 | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -1)
fi
if [[ "$JAVA_MAJOR" != "17" ]]; then
  if [[ -d /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ]]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
  else
    export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
  fi
fi
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/.gradle-user-home}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
[[ -f "$ANDROID_HOME/platforms/android-36/android.jar" ]] || { echo "缺少 Android API 36 platform：$ANDROID_HOME" >&2; exit 1; }
