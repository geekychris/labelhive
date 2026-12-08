#!/usr/bin/env bash
# check-snippets.sh CLOUDSTACK_DIR — validate the two snippets against
# cloud-stack's schema (internal/infra, through cmd/infraedit) on a temp copy
# of its infra/inventory.yaml. The snippets' list items are JSON-style flow
# mappings, so each line is one JSON object.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cs="${1:?usage: check-snippets.sh CLOUDSTACK_DIR [SNIPPET_DIR]}"
snip="${2:-$here}"
[ -f "$cs/infra/inventory.yaml" ] && [ -d "$cs/cmd/infraedit" ] || { echo "not a cloud-stack checkout: $cs" >&2; exit 2; }
command -v jq >/dev/null || { echo "jq is required" >&2; exit 2; }
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
cp "$cs/infra/inventory.yaml" "$tmp/inventory.yaml"
fail=0
items() { sed -n 's/^  - //p' "$1"; }  # the list items of a snippet, one per line

check() { # KIND FILE
  local kind="$1" file="$2" n=0 line
  [ -f "$file" ] || { echo "FAIL missing $file" >&2; fail=1; return; }
  while IFS= read -r line; do
    n=$((n + 1))
    printf '%s' "$line" | jq -e . >/dev/null || { echo "FAIL $file: not JSON: $line" >&2; fail=1; continue; }
    if res="$(cd "$cs" && go run ./cmd/infraedit "upsert-$kind" "$tmp/inventory.yaml" "$line" 2>&1)"; then
      echo "ok   $(basename "$file"): $res"
    else
      echo "FAIL $(basename "$file"): $res" >&2; fail=1
    fi
  done < <(items "$file")
  [ "$n" -gt 0 ] || { echo "FAIL $file has no list item" >&2; fail=1; }
}
check route "$snip/proxyRoutes.snippet.yaml"
check service "$snip/inventory.snippet.yaml"
exit "$fail"
