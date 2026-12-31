#!/usr/bin/env bash
# Check inline links and HTML paths used in our Markdown. No network or SDK.
set -euo pipefail
cd "$(dirname -- "$0")/.."

awk '
  FNR == 1 { fenced = 0 }
  /^[[:space:]]*```/ { fenced = !fenced; next }
  !fenced {
    while (match($0, /\]\([^()[:space:]]+\)|(href|src)="[^"]+"/)) {
      path = substr($0, RSTART, RLENGTH - 1)
      sub(/^(\]\(|href="|src=")/, "", path)
      sub(/[?#].*/, "", path)
      if (path != "" && path !~ /^([a-zA-Z][a-zA-Z0-9+.-]*:|\/\/)/)
        printf "%s\t%d\t%s\n", FILENAME, FNR, path
      $0 = substr($0, RSTART + RLENGTH)
    }
  }
' ./*.md benchmark/README.md docs/*.md |
while IFS=$'\t' read -r file line path; do
  if [[ ! -e ${file%/*}/$path ]]; then
    echo "$file:$line: missing local target: $path" >&2
    exit 1
  fi
done
