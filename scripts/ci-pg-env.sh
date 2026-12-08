#!/usr/bin/env bash
# SURVEY-12: source this (". scripts/ci-pg-env.sh") before `mvn verify` so the
# integration tests get SPRING_DATASOURCE_URL/USERNAME/PASSWORD from the pipeline Postgres.
# Starts Postgres with pg-dev-up (postgres-server pack). If Docker-based Testcontainers
# is available instead, the ITs fall back to it, so a missing pg-dev-up is only fatal
# when neither works (PostgresTestSupport then fails loudly).
if [ -z "${SPRING_DATASOURCE_URL:-}" ]; then
  if command -v pg-dev-up >/dev/null 2>&1; then
    _pg_out="$(pg-dev-up)" || { echo "pg-dev-up failed" >&2; return 1 2>/dev/null || exit 1; }
    # pg-dev-up may export into its own shell only; accept eval-able export lines on stdout.
    if [ -z "${SPRING_DATASOURCE_URL:-}" ]; then
      eval "$(printf '%s\n' "$_pg_out" | grep -E '^(export )?SPRING_DATASOURCE_(URL|USERNAME|PASSWORD)=')"
    fi
    unset _pg_out
  fi
fi
if [ -z "${SPRING_DATASOURCE_URL:-}" ] && ! command -v docker >/dev/null 2>&1; then
  echo "ci-pg-env: SPRING_DATASOURCE_URL unset after pg-dev-up and no Docker; the ITs will fail (by design)." >&2
fi
export SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD
