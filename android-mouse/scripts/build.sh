#!/bin/bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
./gradlew --no-daemon :core:test :app:assembleDebug
echo "$PWD/app/build/outputs/apk/debug/app-debug.apk"
