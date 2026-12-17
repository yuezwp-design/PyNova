#!/bin/bash
# PyNova client build. Needs JDK 17, Android SDK (compileSdk 36),
# Gradle 8.13 and Python 3.12 (Chaquopy build-time).
set -euo pipefail
cd "$(dirname "$0")"
GRADLE_BIN="${GRADLE_BIN:-gradle}"
"$GRADLE_BIN" :app:assembleDebug --no-daemon "$@"
