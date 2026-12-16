#!/usr/bin/env bash
# SURVEY-12: source this (". scripts/ci-pg-env.sh") before `mvn verify` so the integration tests
# get SPRING_DATASOURCE_URL/USERNAME/PASSWORD from the pipeline Postgres.
# Order: already set -> pg-dev-up (if on PATH) -> derive from the postgres-server pack's
# TEST_DATABASE_URL / DATABASE_URL_TEST / CLOUDWS_TEST_DATABASE_URL (postgres://user:pass@host:port/db?sslmode=disable).
# With none of those and no Docker, the ITs start their own embedded Postgres (PostgresTestSupport, SURVEY-17),
# so this only says so; it fails only when LABELHIVE_IT_EMBEDDED_PG=off leaves no database at all.
# Never prints credentials.
_ci_pg_have() { [ -n "${SPRING_DATASOURCE_URL:-}" ]; }
_ci_pg_mask() { sed -E 's#(://)[^/@ ]*@#\1***@#g; s#((PASSWORD|PASS|SECRET|TOKEN)[A-Z_]*=)[^ ]*#\1***#g'; }

_src=preset
if ! _ci_pg_have && command -v pg-dev-up >/dev/null 2>&1; then
  _pg_out="$(pg-dev-up 2>&1)" || { printf '%s\n' "$_pg_out" | _ci_pg_mask >&2; echo "ci-pg-env: pg-dev-up failed" >&2; return 1 2>/dev/null || exit 1; }
  eval "$(printf '%s\n' "$_pg_out" | grep -E '^(export )?SPRING_DATASOURCE_(URL|USERNAME|PASSWORD)=' || true)"
  # Some pg-dev-up builds only print "postgres up: postgresql://user@host:port/db" (trust auth): use that URL below.
  _pg_url="$(printf '%s\n' "$_pg_out" | sed -nE 's#^postgres up: (postgres(ql)?://[^ ]+).*#\1#p' | head -1)"
  unset _pg_out
  _src=pg-dev-up
fi

if ! _ci_pg_have; then
  _url="${TEST_DATABASE_URL:-${DATABASE_URL_TEST:-${CLOUDWS_TEST_DATABASE_URL:-${_pg_url:-}}}}"
  if [[ "$_url" =~ ^postgres(ql)?://([^:@/]*)(:([^@]*))?@([^:/?]+)(:([0-9]+))?/([^?]+)(\?(.*))?$ ]]; then
    SPRING_DATASOURCE_USERNAME="${BASH_REMATCH[2]}"
    SPRING_DATASOURCE_PASSWORD="${BASH_REMATCH[4]}"
    SPRING_DATASOURCE_URL="jdbc:postgresql://${BASH_REMATCH[5]}:${BASH_REMATCH[7]:-5432}/${BASH_REMATCH[8]}"
    [ -n "${BASH_REMATCH[10]}" ] && SPRING_DATASOURCE_URL="$SPRING_DATASOURCE_URL?${BASH_REMATCH[10]}"
    _src=TEST_DATABASE_URL
    echo "ci-pg-env: SPRING_DATASOURCE_* derived from the pack's test database URL (${SPRING_DATASOURCE_URL})" >&2
  fi
  unset _url _pg_url
fi

if ! _ci_pg_have && ! command -v docker >/dev/null 2>&1 && [[ ! "${LABELHIVE_IT_EMBEDDED_PG:-}" =~ ^[[:space:]]*([Oo][Ff][Ff]|[Ff][Aa][Ll][Ss][Ee]|0|[Nn][Oo])[[:space:]]*$ ]]; then
  echo "ci-pg-env: no datasource and no Docker: the integration tests start an embedded Postgres (LABELHIVE_IT_EMBEDDED_PG=off turns that off)." >&2
elif ! _ci_pg_have && ! command -v docker >/dev/null 2>&1; then
  echo "ci-pg-env: no Postgres: SPRING_DATASOURCE_URL unset, no pg-dev-up, no TEST_DATABASE_URL/DATABASE_URL_TEST/CLOUDWS_TEST_DATABASE_URL, no Docker for Testcontainers, and LABELHIVE_IT_EMBEDDED_PG is off." >&2
  echo "ci-pg-env: env (masked): $(env | grep -iE 'pg|postgres|datasource|database_url' | _ci_pg_mask | tr '\n' ' ')" >&2
  unset -f _ci_pg_have _ci_pg_mask
  return 1 2>/dev/null || exit 1
fi
if _ci_pg_have; then echo "ci-pg-env: database source: ${_src} ($(printf '%s' "$SPRING_DATASOURCE_URL" | _ci_pg_mask))" >&2
else echo "ci-pg-env: database source: embedded/testcontainers (no datasource configured)" >&2; fi
unset _src
unset -f _ci_pg_have _ci_pg_mask
if [ -n "${SPRING_DATASOURCE_URL:-}" ]; then export SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD; fi
