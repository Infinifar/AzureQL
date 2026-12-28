#!/usr/bin/env bash
# Pass Gradle options to both invocations. Compiles UI tests without starting a device.
set -euo pipefail
cd "$(dirname -- "$0")/.."
tasks=$(scripts/check-fast.sh)
ui_tasks=()
while IFS= read -r task; do ui_tasks+=("$task"); done <<< "$tasks"
./gradlew :app:assembleDebug testDebugUnitTest lintDebug "$@"
./gradlew "${ui_tasks[@]}" "$@"
