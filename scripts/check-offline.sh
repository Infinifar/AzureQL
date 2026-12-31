#!/usr/bin/env bash
# Full checkout required. Only the Android task list goes to stdout.
set -euo pipefail
cd "$(dirname -- "$0")/.."

for script in gradlew scripts/*.sh; do
  [[ -x $script ]] || { echo "Not executable: $script" >&2; exit 1; }
  bash -n "$script"
done
scripts/check-docs.sh
scripts/check-fast.sh
