#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
# Requires JDK 17, Android SDK, Gradle 8.13, Python 3.12 (and 3.11 for client32).
# Set ANDROID_HOME / local.properties sdk.dir before building.
gradle :app:${TASK:-assembleClientDebug} --no-daemon "$@"
