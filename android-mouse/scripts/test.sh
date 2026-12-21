#!/bin/bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
./gradlew --no-daemon :core:test
