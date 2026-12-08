#!/usr/bin/env bash
# SURVEY-12: source this (". scripts/ci-pg-env.sh") before `mvn verify` so the integration
# tests get SPRING_DATASOURCE_URL/USERNAME/PASSWORD from the pipeline Postgres (postgres-server pack).
# The export mechanism of pg-dev-up is NOT documented in this repo, so this script accepts every
# plausible form (already in env, shell function/env file, export lines on stdout) and, when
# nothing works, fails the step with diagnostics instead of letting the ITs error out later.
_ci_pg_fail() { echo "ci-pg-env: $*" >&2; }
_ci_pg_have() { [ -n "${SPRING_DATASOURCE_URL:-}" ]; }

if ! _ci_pg_have; then
  if type pg-dev-up >/dev/null 2>&1; then
    _pg_out="$(pg-dev-up 2>&1)" || { echo "$_pg_out" >&2; _ci_pg_fail "pg-dev-up failed"; return 1 2>/dev/null || exit 1; }
    printf '%s\n' "$_pg_out" >&2
    # stdout export lines (VAR=value or export VAR=value), only the three DB variables
    if ! _ci_pg_have; then
      eval "$(printf '%s\n' "$_pg_out" | grep -E '^(export )?SPRING_DATASOURCE_(URL|USERNAME|PASSWORD)=')"
    fi
    # env files such a tool might write
    if ! _ci_pg_have; then
      for _f in "$HOME/.pg-dev.env" "$HOME/.pg-dev-env" /etc/profile.d/pg-dev.sh /tmp/pg-dev.env; do
        [ -r "$_f" ] && . "$_f"
        _ci_pg_have && break
      done
    fi
    unset _pg_out _f
  else
    echo "ci-pg-env: pg-dev-up not found on PATH" >&2
  fi
fi

if ! _ci_pg_have && ! command -v docker >/dev/null 2>&1; then
  echo "ci-pg-env: diagnostics: PATH=$PATH" >&2
  echo "ci-pg-env: diagnostics: pg-dev-up -> $(command -v pg-dev-up || echo missing); env: $(env | grep -iE 'pg|postgres|datasource' | sed 's/PASSWORD=.*/PASSWORD=***/' | tr '\n' ' ')" >&2
  _ci_pg_fail "no Postgres: SPRING_DATASOURCE_URL unset after pg-dev-up and no Docker for Testcontainers. Declare the postgres-server pack and make pg-dev-up export SPRING_DATASOURCE_URL/USERNAME/PASSWORD."
  return 1 2>/dev/null || exit 1
fi
unset -f _ci_pg_fail _ci_pg_have
export SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD
