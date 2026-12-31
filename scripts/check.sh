#!/usr/bin/env bash
# One task graph for local and CI builds. UI tests are compiled, not run.
set -euo pipefail
cd "$(dirname -- "$0")/.."
tasks=$(scripts/check-offline.sh)
ui_tasks=()
while IFS= read -r task; do ui_tasks+=("$task"); done <<< "$tasks"
./gradlew :app:assembleDebug testDebugUnitTest lintDebug "${ui_tasks[@]}" "$@"

version=$(sed -n 's/^[[:space:]]*val appVersionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts)
apk="app/build/outputs/apk/debug/AzureQL-$version-debug.apk"
[[ -n $version && -s $apk ]] || { echo "Missing or empty Debug APK: $apk" >&2; exit 1; }

# A module with tests must produce at least one JUnit test case on a clean build.
for sources in {app,core/*,feature/*}/src/test; do
  [[ -d $sources ]] || continue
  module=${sources%/src/test}
  if ! grep -q '<testcase ' "$module"/build/test-results/testDebugUnitTest/TEST-*.xml; then
    echo "No Debug unit test results for $module" >&2
    exit 1
  fi
done
echo "Verified $apk"
