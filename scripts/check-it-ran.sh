#!/usr/bin/env bash
# SURVEY-18: fail if the database-backed ITs were skipped or did not run (a skipped IT is a green build with no coverage).
# Usage: bash scripts/check-it-ran.sh [failsafe-reports-dir]
dir="${1:-backend/target/failsafe-reports}"
rc=0
for c in com.datalabel.service.EndToEndIT com.datalabel.service.UniqueExternalIdIT; do
  f="$dir/TEST-$c.xml"
  if [ ! -f "$f" ]; then echo "check-it-ran: $c did not run (no $f)" >&2; rc=1; continue; fi
  head="$(grep -m1 -o '<testsuite [^>]*>' "$f")"
  tests="$(printf '%s' "$head" | sed -nE 's/.* tests="([0-9]+)".*/\1/p')"
  skipped="$(printf '%s' "$head" | sed -nE 's/.* skipped="([0-9]+)".*/\1/p')"
  if [ -z "$tests" ] || [ "$tests" -eq 0 ]; then echo "check-it-ran: $c ran 0 tests" >&2; rc=1
  elif [ "${skipped:-0}" -gt 0 ]; then echo "check-it-ran: $c skipped ${skipped} of ${tests} tests (no database?)" >&2; rc=1
  else echo "check-it-ran: $c ran ${tests} tests, none skipped"; fi
done
exit $rc
