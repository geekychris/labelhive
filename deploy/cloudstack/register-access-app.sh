#!/usr/bin/env bash
# deploy/cloudstack/register-access-app.sh — register LabelHive as an OpenID
# Connect client of a site's cloud-stack (cloud-stack docs/APP_SIGN_IN.md, W1+W2).
#
# The client secret is made in the app's own cluster (Secret labelhive-oidc,
# key client-secret) and is never printed, put on a command line or sent
# anywhere: cloud-stack receives only its SHA-256.
set -euo pipefail

# Never run traced: xtrace would print the commands that handle the secret.
case "$-" in *x*) echo "register-access-app.sh: refusing to run under 'bash -x' (it would trace the client secret)" >&2; exit 2 ;; esac
case ",${SHELLOPTS:-}," in *,xtrace,*) echo "register-access-app.sh: refusing to run with xtrace set" >&2; exit 2 ;; esac

usage() {
  cat <<'U'
usage: register-access-app.sh [--render]

  (none)    make the client Secret in this cluster if it is absent, then
            PUT the client registration plus the Secret's SHA-256 to the
            site's cloud-stack (/v1/access/apps/labelhive) over ssh
  --render  print the client registration JSON and stop; contacts nothing

Settings (environment):
  SITE                       home or orlando: defaults for the two below
  OIDC_ZONE                  the site's public zone; the app is https://labelhive.$OIDC_ZONE/
  OIDC_PROXY_HTTPS_PORT      the proxy's https port on the LAN (443; home: 8443)
  NAMESPACE (labelhive)      the app's namespace; the Secret is NAMESPACE/labelhive-oidc
  KUBECTL (kubectl)          the app's cluster's kubectl, e.g. "microk8s kubectl"
  OIDC_CLOUDSTACK_SSH        ssh target of the host running the site's cloud-stack
  OIDC_CLOUDSTACK_SSH_OPTS   extra ssh options (optional)
  OIDC_CLOUDSTACK_KUBECTL (kubectl)   kubectl on that host
  OIDC_CLOUDSTACK_NAMESPACE (cloudstack)
U
  exit "${1:-0}"
}

die() { echo "register-access-app.sh: $*" >&2; exit 1; }

render=0
case "${1:-}" in
  "") ;;
  --render) render=1; [ $# -eq 1 ] || usage 2 ;;
  -h|--help) usage ;;
  *) echo "unknown argument $1" >&2; usage 2 ;;
esac
[ $# -le 1 ] || usage 2

CLIENT_ID=labelhive ROUTE=labelhive SECRET_NAME=labelhive-oidc

case "${SITE:-}" in
  "") ;;
  home) : "${OIDC_ZONE:=hitorro.com}" "${OIDC_PROXY_HTTPS_PORT:=8443}" ;;
  orlando) : "${OIDC_ZONE:=geekychris.com}" "${OIDC_PROXY_HTTPS_PORT:=443}" ;;
  *) die "SITE must be home or orlando: $SITE" ;;
esac
[ -n "${OIDC_ZONE:-}" ] || die "OIDC_ZONE is not set (the site's public zone, e.g. hitorro.com), or set SITE=home|orlando"
OIDC_PROXY_HTTPS_PORT="${OIDC_PROXY_HTTPS_PORT:-443}"
NAMESPACE="${NAMESPACE:-labelhive}"
[[ "$OIDC_ZONE" =~ ^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]] || die "OIDC_ZONE must be a DNS zone: $OIDC_ZONE"
[[ "$OIDC_PROXY_HTTPS_PORT" =~ ^[0-9]{1,5}$ ]] && [ "$OIDC_PROXY_HTTPS_PORT" -ge 1 ] && [ "$OIDC_PROXY_HTTPS_PORT" -le 65535 ] ||
  die "OIDC_PROXY_HTTPS_PORT must be a port: $OIDC_PROXY_HTTPS_PORT"
[[ "$NAMESPACE" =~ ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$ ]] || die "NAMESPACE must be a Kubernetes namespace name: $NAMESPACE"

APP_URL="https://$ROUTE.$OIDC_ZONE"
if [ "$OIDC_PROXY_HTTPS_PORT" = 443 ]; then lan_port=""; else lan_port=":$OIDC_PROXY_HTTPS_PORT"; fi

# client_json prints the registration (no secret): exact redirect URIs, the
# public name, and at a site whose proxy listens on another https port on the
# LAN that name with the port too.
client_json() {
  local redirects="\"$APP_URL/login/oauth2/code/cloudstack\"" logouts="\"$APP_URL/\""
  if [ -n "$lan_port" ]; then
    redirects="$redirects,\"$APP_URL$lan_port/login/oauth2/code/cloudstack\""
    logouts="$logouts,\"$APP_URL$lan_port/\""
  fi
  printf '{"name":"LabelHive","roles":["admin","labeler"],"routes":["%s"],"redirectUris":[%s],"postLogoutRedirectUris":[%s],"public":false}\n' \
    "$ROUTE" "$redirects" "$logouts"
}

if [ "$render" = 1 ]; then
  client_json
  exit 0
fi

: "${KUBECTL:=kubectl}"
: "${OIDC_CLOUDSTACK_KUBECTL:=kubectl}"
: "${OIDC_CLOUDSTACK_NAMESPACE:=cloudstack}"
[ -n "${OIDC_CLOUDSTACK_SSH:-}" ] || die "OIDC_CLOUDSTACK_SSH is not set: the ssh target of the host running the site's cloud-stack"
[[ "$OIDC_CLOUDSTACK_NAMESPACE" =~ ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$ ]] || die "OIDC_CLOUDSTACK_NAMESPACE must be a namespace name: $OIDC_CLOUDSTACK_NAMESPACE"

# Every tool is checked before the first side effect (kubectl is the user's
# own setting and may be a multi-word command such as "microk8s kubectl").
need() { command -v "$1" >/dev/null 2>&1 || die "$1 is required but not on PATH ($PATH)"; }
for tool in openssl base64 ssh tr cut head; do need "$tool"; done
# shellcheck disable=SC2086
set -- $KUBECTL; need "$1"; set --
# sha256_hex: SHA-256 of stdin as 64 hex digits. GNU has sha256sum; macOS has
# shasum; openssl is the last resort (its output ends in the digest).
if command -v sha256sum >/dev/null 2>&1; then
  sha256_hex() { sha256sum | cut -d' ' -f1; }
elif command -v shasum >/dev/null 2>&1; then
  sha256_hex() { shasum -a 256 | cut -d' ' -f1; }
else
  need sed
  sha256_hex() { openssl dgst -sha256 | sed 's/.*= *//'; }
fi
# b64_decode: GNU and recent macOS take -d, older macOS -D; openssl always works.
if printf 'QQ==' | base64 -d >/dev/null 2>&1; then
  b64_decode() { base64 -d; }
elif printf 'QQ==' | base64 -D >/dev/null 2>&1; then
  b64_decode() { base64 -D; }
else
  b64_decode() { openssl base64 -d -A; }
fi

# The Secret: made here, in the app's cluster, only if absent. The value goes
# from openssl to kubectl through a pipe: not a variable, not an argument.
# shellcheck disable=SC2086
$KUBECTL create namespace "$NAMESPACE" --dry-run=client -o yaml | $KUBECTL apply -f - >/dev/null ||
  die "couldn't make namespace $NAMESPACE"
# shellcheck disable=SC2086
if ! $KUBECTL -n "$NAMESPACE" get secret "$SECRET_NAME" >/dev/null 2>&1; then
  # shellcheck disable=SC2086
  openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n' |
    $KUBECTL -n "$NAMESPACE" create secret generic "$SECRET_NAME" --from-file=client-secret=/dev/stdin >/dev/null ||
    die "couldn't make Secret $NAMESPACE/$SECRET_NAME"
  echo "  made the client secret $NAMESPACE/$SECRET_NAME (not shown)"
fi

# Only the hash leaves.
# shellcheck disable=SC2086
hash="$($KUBECTL -n "$NAMESPACE" get secret "$SECRET_NAME" -o jsonpath='{.data.client-secret}' | b64_decode | sha256_hex)"
[[ "$hash" =~ ^[0-9a-f]{64}$ ]] || die "couldn't read the client secret $NAMESPACE/$SECRET_NAME"

json="$(client_json)"
body="${json%\}}"',"secretSha256":"'"$hash"'"}'

# Through the api pod, which holds the API token, so no token leaves cloud-stack's host.
remote="$OIDC_CLOUDSTACK_KUBECTL -n '$OIDC_CLOUDSTACK_NAMESPACE' exec -i deploy/cloudstack-api -c api -- sh -c 'curl -sS -o /tmp/oidc-app.json -w \"%{http_code}\" -X PUT -H \"Authorization: Bearer \$API_BEARER_TOKEN\" -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:8080/v1/access/apps/$CLIENT_ID; echo; head -c 400 /tmp/oidc-app.json; rm -f /tmp/oidc-app.json'"
# shellcheck disable=SC2086
out="$(printf '%s' "$body" | ssh -o ConnectTimeout=15 ${OIDC_CLOUDSTACK_SSH_OPTS:-} "$OIDC_CLOUDSTACK_SSH" "bash -c $(printf '%q' "$remote")")" ||
  die "couldn't reach the site's cloud-stack on $OIDC_CLOUDSTACK_SSH to register $CLIENT_ID"
case "$(printf '%s\n' "$out" | head -1)" in
  200) echo "  registered OIDC client $CLIENT_ID with the site's cloud-stack (issuer https://auth.$OIDC_ZONE)" ;;
  404) die "the site's cloud-stack doesn't know /v1/access yet (update it first): $(printf '%s\n' "$out" | tail -1)" ;;
  *) die "registering $CLIENT_ID failed: $out" ;;
esac
