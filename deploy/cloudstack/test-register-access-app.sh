#!/usr/bin/env bash
# Tests for register-access-app.sh and the snippets. The script runs under
# env -i with PATH set to ONE directory: stubs for kubectl, ssh, curl and openssl,
# plus symlinks to the real plain tools it needs (found on the caller's PATH,
# wherever they live: /usr/bin, /bin, Homebrew...). So nothing the script
# needs can hide on a PATH that only this machine has, and it runs the same
# on Linux and macOS. No jq. Usage: test-register-access-app.sh [CLOUDSTACK_DIR]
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

# Plain tools the script, the stubs and this test use. sha256sum and shasum are
# linked only in the digest cases below; base64/tr/cut/head/cat/wc/sed/grep/env/bash always.
core_tools="bash env cat base64 tr cut head wc sed grep dirname"
link_tools() { # dir tool...: symlink each tool found on the caller's PATH into dir
  local d="$1" t p; shift; mkdir -p "$d"
  for t in "$@"; do p="$(command -v "$t" 2>/dev/null)" && case "$p" in /*) ln -sf "$p" "$d/$t" ;; esac; done
}
# shellcheck disable=SC2086
for t in $core_tools; do command -v "$t" >/dev/null || { echo "test needs $t on PATH"; exit 2; }; done
if command -v sha256sum >/dev/null; then hsh() { sha256sum | cut -d' ' -f1; }
elif command -v shasum >/dev/null; then hsh() { shasum -a 256 | cut -d' ' -f1; }
else echo "test needs sha256sum or shasum"; exit 2; fi
# jq-free JSON reads for the flat client JSON: arr KEY -> inside of "KEY":[...], val KEY -> scalar or string.
arr() { sed -n "s/.*\"$1\":\[\([^]]*\)\].*/\1/p"; }
val() { sed -n "s/.*\"$1\":\"\{0,1\}\([^\",}]*\)\"\{0,1\}[,}].*/\1/p"; }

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
# shellcheck disable=SC2086
link_tools "$work/bin" $core_tools
link_tools "$work/bin" sha256sum shasum

run() { # env assignments in "$@" before --; resets stub state
  rm -f "$work"/{calls.log,creates.log,secret,ssh.stdin,out,err}; : > "$work/calls.log"
  env -i PATH="$work/bin" STUB_DIR="$work" STUB_SECRET="$SECRET" "$@" >"$work/out" 2>"$work/err"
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
  got="[$(arr redirectUris < "$work/out")"
  expect "render redirects $1:$2" "$got" "${exp}"
  want_logout="[\"https://labelhive.$1/\""; [ "$2" = 443 ] || want_logout="$want_logout,\"https://labelhive.$1:$2/\""
  expect "render logout $1:$2" "[$(arr postLogoutRedirectUris < "$work/out")" "$want_logout"
  expect "render roles $1:$2" "$(arr roles < "$work/out")|$(val public < "$work/out")|$(arr routes < "$work/out")|$(grep -c secretSha256 < "$work/out")" '"admin","labeler"|false|"labelhive"|0'
done
run env SITE=orlando bash "$script" --render; expect "render SITE=orlando" "$(arr redirectUris < "$work/out" | cut -d, -f1)" "\"https://labelhive.geekychris.com/login/oauth2/code/cloudstack\""

# render-contacts-nothing (stubs on PATH, and none at all)
run env OIDC_ZONE=hitorro.com bash "$script" --render
expect "render contacts nothing" "$(calls)" 0
rc=0; env -i PATH="$work/none" OIDC_ZONE=hitorro.com "$(command -v bash)" "$script" --render >/dev/null 2>&1 || rc=$?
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
want="$(tr -d '\n' < "$work/secret" | hsh)"
expect "stub cluster holds the secret" "$(tr -d '\n' < "$work/secret")" "$SECRET"
expect "PUT body hash" "$(val secretSha256 < "$work/ssh.stdin")" "$want"
expect "PUT body route/roles" "$(arr routes < "$work/ssh.stdin")|$(arr roles < "$work/ssh.stdin")" '"labelhive"|"admin","labeler"'
if grep -rqF "$SECRET" "$work/calls.log" "$work/ssh.stdin" "$work/out" "$work/err"; then bad "secret never leaves" "secret value found in argv/stdin/stdout/stderr"; else ok "secret never leaves"; fi
grep -q "v1/access/apps/labelhive" "$work/calls.log" && ok "PUT path" || bad "PUT path" "missing"
grep -q '^openssl rand' "$work/calls.log" && ok "openssl rand used" || bad "openssl rand used" "missing"

# register-secret-idempotent
rm -f "$work/creates.log"
rm -f "$work/calls.log"; : > "$work/calls.log"
printf '%s' "existing-secret-value" > "$work/secret"
env -i PATH="$work/bin" STUB_DIR="$work" STUB_SECRET="$SECRET" "${env_ok[@]}" bash "$script" >"$work/out" 2>"$work/err"; rc=$?
expect "idempotent rc" "$rc" 0
[ ! -f "$work/creates.log" ] && ok "no create when Secret exists" || bad "no create when Secret exists" "created"
expect "hash of existing value" "$(val secretSha256 < "$work/ssh.stdin")" "$(printf '%s' existing-secret-value | hsh)"

# register-error-paths
run env "${env_ok[@]}" STUB_HTTP=500 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "failed" "$work/err" && ! grep -qF "$SECRET" "$work/out" "$work/err"; then ok "non-200 fails"; else bad "non-200" "rc=$rc"; fi
run env "${env_ok[@]}" STUB_HTTP=404 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "doesn't know /v1/access" "$work/err"; then ok "404 fails"; else bad "404" "rc=$rc"; fi
run env "${env_ok[@]}" STUB_SSH_FAIL=1 bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q "couldn't reach" "$work/err" && ! grep -qF "$SECRET" "$work/out" "$work/err"; then ok "ssh failure fails"; else bad "ssh failure" "rc=$rc"; fi
run env OIDC_ZONE=hitorro.com bash "$script"; rc=$?
if [ "$rc" -ne 0 ] && grep -q OIDC_CLOUDSTACK_SSH "$work/err" && [ "$(calls)" = 0 ]; then ok "missing ssh target fails before any call"; else bad "missing ssh target" "rc=$rc"; fi

# digest-tool-variants: GNU-only (sha256sum) and macOS-only (shasum) PATHs give the same hash
want="$(printf '%s' existing-secret-value | hsh)"
for variant in sha256sum shasum; do
  command -v "$variant" >/dev/null || { echo "skip $variant-only PATH ($variant not installed here)"; continue; }
  vdir="$work/only-$variant"; cp -R "$work/bin" "$vdir"; rm -f "$vdir/sha256sum" "$vdir/shasum"; link_tools "$vdir" "$variant"
  rm -f "$work/creates.log"; : > "$work/calls.log"; printf '%s' "existing-secret-value" > "$work/secret"
  env -i PATH="$vdir" STUB_DIR="$work" STUB_SECRET="$SECRET" "${env_ok[@]}" bash "$script" >"$work/out" 2>"$work/err"; rc=$?
  expect "$variant-only PATH rc" "$rc" 0
  expect "$variant-only PATH hash" "$(val secretSha256 < "$work/ssh.stdin")" "$want"
done
printf '%s' abc | hsh | grep -q '^ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad$' && ok "digest known vector" || bad "digest known vector" "sha256(abc)"

# missing-tool: fails early, names the tool, no kubectl/ssh call made
for missing in base64 ssh kubectl; do
  mdir="$work/no-$missing"; cp -R "$work/bin" "$mdir"; rm -f "$mdir/$missing"
  : > "$work/calls.log"; rm -f "$work/creates.log" "$work/secret"
  env -i PATH="$mdir" STUB_DIR="$work" STUB_SECRET="$SECRET" "${env_ok[@]}" bash "$script" >"$work/out" 2>"$work/err"; rc=$?
  if [ "$rc" -ne 0 ] && grep -q "$missing is required" "$work/err" && [ "$(calls)" = 0 ]; then ok "missing $missing fails early"; else bad "missing $missing" "rc=$rc calls=$(calls) err=$(cat "$work/err")"; fi
done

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
