#!/usr/bin/env bash
# Tests for register-access-app.sh and the snippets, with stub kubectl, ssh,
# curl and openssl on PATH. Usage: test-register-access-app.sh [CLOUDSTACK_DIR]
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
script="$here/register-access-app.sh"
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
cs_dir="${1:-}"
pass=0 failn=0
ok()  { pass=$((pass + 1)); echo "ok   $1"; }
bad() { failn=$((failn + 1)); echo "FAIL $1: $2"; }
expect() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1" "want [$3] got [$2]"; fi; }

SECRET="S3CR3T-VALUE-abcdefghijklmnopqrstuvwxyz0123456789"
mkdir -p "$work/bin"
# Stubs append "tool argv" to calls.log and stdin to <tool>.stdin.
cat > "$work/bin/kubectl" <<'S'
#!/usr/bin/env bash
echo "kubectl $*" >> "$STUB_DIR/calls.log"
case "$*" in
  *"create namespace"*) echo "kind: Namespace" ;;
  "apply -f -") cat >/dev/null ;;
  *"get secret"*"jsonpath"*) [ -f "$STUB_DIR/secret" ] && base64 < "$STUB_DIR/secret" | tr -d '\n'; [ -f "$STUB_DIR/secret" ] || exit 1 ;;
  *"get secret"*) [ -f "$STUB_DIR/secret" ] || exit 1 ;;
  *"create secret"*) cat > "$STUB_DIR/secret"; echo "created" >> "$STUB_DIR/creates.log" ;;
esac
S
cat > "$work/bin/ssh" <<'S'
#!/usr/bin/env bash
echo "ssh $*" >> "$STUB_DIR/calls.log"
cat > "$STUB_DIR/ssh.stdin"
[ -n "${STUB_SSH_FAIL:-}" ] && { echo "ssh: connect refused" >&2; exit 255; }
printf '%s\n{}' "${STUB_HTTP:-200}"
S
for t in curl; do printf '#!/usr/bin/env bash\necho "curl $*" >> "$STUB_DIR/calls.log"\n' > "$work/bin/$t"; done
cat > "$work/bin/openssl" <<'S'
#!/usr/bin/env bash
echo "openssl $*" >> "$STUB_DIR/calls.log"
printf '%s\n' "$STUB_SECRET"
S
chmod +x "$work/bin"/*

run() { # env assignments in "$@" before --; resets stub state
  rm -f "$work"/{calls.log,creates.log,secret,ssh.stdin,out,err}; : > "$work/calls.log"
  env -i PATH="$work/bin:/usr/bin:/bin" STUB_DIR="$work" STUB_SECRET="$SECRET" "$@" >"$work/out" 2>"$work/err"
}
calls() { wc -l < "$work/calls.log" | tr -d ' '; }
env_ok=(OIDC_ZONE=hitorro.com OIDC_CLOUDSTACK_SSH=ops@cs.example)

# render-json
for combo in "hitorro.com 8443" "geekychris.com 443" "example.org 443"; do
  set -- $combo
  run env OIDC_ZONE="$1" OIDC_PROXY_HTTPS_PORT="$2" bash "$script" --render
  rc=$?
  expect "render rc $1:$2" "$rc" 0
  exp="[\"https://labelhive.$1/login/oauth2/code/cloudstack\""
  [ "$2" = 443 ] || exp="$exp,\"https://labelhive.$1:$2/login/oauth2/code/cloudstack\""
  got="$(jq -c .redirectUris < "$work/out" | sed 's/\]$//')"
  expect "render redirects $1:$2" "$got" "${exp}"
  want_logout="[\"https://labelhive.$1/\""; [ "$2" = 443 ] || want_logout="$want_logout,\"https://labelhive.$1:$2/\""
  expect "render logout $1:$2" "$(jq -c .postLogoutRedirectUris < "$work/out" | sed 's/\]$//')" "$want_logout"
  expect "render roles $1:$2" "$(jq -c '[.roles,.public,.routes,has("secretSha256")]' < "$work/out")" '[["admin","labeler"],false,["labelhive"],false]'
done
run env SITE=orlando bash "$script" --render; expect "render SITE=orlando" "$(jq -r '.redirectUris[0]' < "$work/out")" "https://labelhive.geekychris.com/login/oauth2/code/cloudstack"

# render-contacts-nothing (stubs on PATH, and none at all)
run env OIDC_ZONE=hitorro.com bash "$script" --render
expect "render contacts nothing" "$(calls)" 0
rc=0; env -i PATH=/usr/bin:/bin OIDC_ZONE=hitorro.com bash "$script" --render >/dev/null 2>&1 || rc=$?
expect "render without kubectl/ssh on PATH" "$rc" 0

# render-validation
for bad_env in "OIDC_ZONE=Bad_Zone" "OIDC_ZONE=" "OIDC_ZONE=x.com OIDC_PROXY_HTTPS_PORT=99999" "OIDC_ZONE=x.com OIDC_PROXY_HTTPS_PORT=abc" "OIDC_ZONE=x.com NAMESPACE=Bad_NS" "SITE=nowhere"; do
  # shellcheck disable=SC2086
  run env $bad_env bash "$script" --render; rc=$?
  if [ "$rc" -ne 0 ] && [ -s "$work/err" ] && [ "$(calls)" = 0 ]; then ok "invalid [$bad_env] rejected"; else bad "invalid [$bad_env]" "rc=$rc calls=$(calls)"; fi
done

# register-secret-never-leaves
run env "${env_ok[@]}" bash "$script"; rc=$?
expect "register rc" "$rc" 0
expect "secret created once" "$(wc -l < "$work/creates.log" | tr -d ' ')" 1
want="$(tr -d '\n' < "$work/secret" | sha256sum | cut -d' ' -f1)"
expect "stub cluster holds the secret" "$(tr -d '\n' < "$work/secret")" "$SECRET"
expect "PUT body hash" "$(jq -r .secretSha256 < "$work/ssh.stdin")" "$want"
expect "PUT body route/roles" "$(jq -c '[.routes,.roles]' < "$work/ssh.stdin")" '[["labelhive"],["admin","labeler"]]'
if grep -rqF "$SECRET" "$work/calls.log" "$work/ssh.stdin" "$work/out" "$work/err"; then bad "secret never leaves" "secret value found in argv/stdin/stdout/stderr"; else ok "secret never leaves"; fi
grep -q "v1/access/apps/labelhive" "$work/calls.log" && ok "PUT path" || bad "PUT path" "missing"
grep -q '^openssl rand' "$work/calls.log" && ok "openssl rand used" || bad "openssl rand used" "missing"

# register-secret-idempotent
rm -f "$work/creates.log"
rm -f "$work/calls.log"; : > "$work/calls.log"
printf '%s' "existing-secret-value" > "$work/secret"
env -i PATH="$work/bin:/usr/bin:/bin" STUB_DIR="$work" STUB_SECRET="$SECRET" "${env_ok[@]}" bash "$script" >"$work/out" 2>"$work/err"; rc=$?
expect "idempotent rc" "$rc" 0
[ ! -f "$work/creates.log" ] && ok "no create when Secret exists" || bad "no create when Secret exists" "created"
expect "hash of existing value" "$(jq -r .secretSha256 < "$work/ssh.stdin")" "$(printf '%s' existing-secret-value | sha256sum | cut -d' ' -f1)"

# register-error-paths
run env "${env_ok[@]}" STUB_HTTP=500 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "failed" "$work/err" && ! grep -qF "$SECRET" "$work/out" "$work/err"; then ok "non-200 fails"; else bad "non-200" "rc=$rc"; fi
run env "${env_ok[@]}" STUB_HTTP=404 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "doesn't know /v1/access" "$work/err"; then ok "404 fails"; else bad "404" "rc=$rc"; fi
run env "${env_ok[@]}" STUB_SSH_FAIL=1 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "couldn't reach" "$work/err" && ! grep -qF "$SECRET" "$work/out" "$work/err"; then ok "ssh failure fails"; else bad "ssh failure" "rc=$rc"; fi
run env OIDC_ZONE=hitorro.com bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q OIDC_CLOUDSTACK_SSH "$work/err" && [ "$(calls)" = 0 ]; then ok "missing ssh target fails before any call"; else bad "missing ssh target" "rc=$rc"; fi

# no-trace
run env OIDC_ZONE=hitorro.com bash -x "$script" --render; rc=$?
if [ "$rc" -ne 0 ] && grep -q "refusing" "$work/err"; then ok "refuses bash -x"; else bad "refuses bash -x" "rc=$rc"; fi
run env OIDC_ZONE=hitorro.com SHELLOPTS=xtrace bash "$script" --render; rc=$?
[ "$rc" -ne 0 ] && ok "refuses SHELLOPTS=xtrace" || bad "refuses SHELLOPTS=xtrace" "rc=0"

# static-grep
if grep -nE '(echo|printf)[^|]*\$\{?(secret|SECRET|client_secret)\b[^_A-Za-z]' "$script"; then bad "static grep" "secret variable printed"; else ok "static: no echo/printf of a secret variable"; fi
if grep -nE '^\s*(\.|source)\s' "$script"; then bad "static grep" "sources a file"; else ok "static: sources nothing"; fi
if grep -nE 'deploy/lib|cloud-stack/' "$script" | grep -v '^[0-9]*:#'; then bad "static grep" "references cloud-stack files"; else ok "static: no cloud-stack files"; fi
grep -q -- '--from-literal' "$script" && bad "static grep" "secret on a command line" || ok "static: no --from-literal"

# lint
bash -n "$script" && bash -n "$here/check-snippets.sh" && ok "bash -n" || bad "bash -n" ""
if command -v shellcheck >/dev/null; then shellcheck "$script" "$here/check-snippets.sh" && ok shellcheck || bad shellcheck ""; else echo "skip shellcheck (not installed)"; fi

# snippets-validate
if [ -n "$cs_dir" ]; then
  "$here/check-snippets.sh" "$cs_dir" >"$work/out" 2>"$work/err" && ok "snippets validate" || bad "snippets validate" "$(cat "$work/err")"
  mkdir "$work/badsnip"
  printf 'proxyRoutes:\n  - {"name": "labelhive", "service": "mp2/labelhive", "exposure": "nonsense"}\n' > "$work/badsnip/proxyRoutes.snippet.yaml"
  printf 'services:\n  - {"name": "labelhive", "bogus": 1}\n' > "$work/badsnip/inventory.snippet.yaml"
  "$here/check-snippets.sh" "$cs_dir" "$work/badsnip" >"$work/out" 2>"$work/err" && bad "bad snippets rejected" "passed" || ok "bad snippets rejected"
  [ "$(grep -c '^FAIL' "$work/err")" = 2 ] && ok "both bad snippets reported" || bad "both reported" "$(cat "$work/err")"
else echo "skip snippets-validate (no CLOUDSTACK_DIR)"; fi

echo "$pass passed, $failn failed"; [ "$failn" = 0 ]
