#!/usr/bin/env bash
# The read-only Android check only receives feature/ and settings.gradle.kts.
# Keep stdout limited to the Gradle tasks consumed by check-offline.sh.
set -euo pipefail
cd "$(dirname -- "$0")/.."

fail() { printf 'Android test setup: %s\n' "$*" >&2; exit 1; }

# Keep existing coverage even when a source directory disappears.
for name in backup dependency env log mcp script settings; do
  [[ -d feature/$name/src/androidTest ]] || fail "missing feature/$name/src/androidTest"
done

for tests in feature/*/src/androidTest; do
  module=${tests%/src/androidTest}
  name=${module#feature/}
  [[ $name =~ ^[a-zA-Z0-9_-]+$ ]] || fail "invalid module name: $name"
  grep -Eq "^[[:space:]]*include\\([[:space:]]*\":feature:$name\"[[:space:]]*\\)" settings.gradle.kts \
    || fail "$module is absent from settings.gradle.kts"
  [[ -n $(find "$tests" -type f \( -name '*.kt' -o -name '*.java' \) -print -quit) ]] \
    || fail "no test sources under $tests"
  grep -Eq '^[[:space:]]*testInstrumentationRunner[[:space:]]*=' "$module/build.gradle.kts" \
    || fail "missing test runner for $module"
  if grep -rq 'androidx\.compose\.ui\.test' "$tests"; then
    grep -Eq '^[[:space:]]*androidTestImplementation\(libs\.compose\.ui\.test\.junit4\)' "$module/build.gradle.kts" \
      || fail "missing Compose test dependency for $module"
  fi
  printf ':feature:%s:compileDebugAndroidTestKotlin\n' "$name"
done
