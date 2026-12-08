# LabelHive's wiring into a site's cloud-stack

What cloud-stack's `docs/APP_SIGN_IN.md` checklist (W1–W4) asks of the app's own repo.

| | File | |
|---|---|---|
| W1 | `register-access-app.sh` | `--render` prints the client JSON and contacts nothing |
| W2 | `register-access-app.sh` | makes Secret `labelhive/labelhive-oidc` (key `client-secret`) in the app's cluster; only its SHA-256 is sent |
| W3 | `proxyRoutes.snippet.yaml` | route `labelhive` (service `mp2/labelhive`, exposure `login`) |
| W4 | `inventory.snippet.yaml` | the `labelhive` service line |

## Run order

1. Paste the two snippets into the site's `infra/inventory.yaml` (cloud-stack) and merge.
2. On a host that can reach the app's cluster and ssh to cloud-stack's host:

   ```sh
   SITE=home OIDC_CLOUDSTACK_SSH=user@cloudstack-host ./register-access-app.sh
   ```

   Settings (`-h` lists them): `SITE` (home/orlando) or `OIDC_ZONE` + `OIDC_PROXY_HTTPS_PORT`, `NAMESPACE`, `KUBECTL`,
   `OIDC_CLOUDSTACK_SSH[_OPTS]`, `OIDC_CLOUDSTACK_KUBECTL`, `OIDC_CLOUDSTACK_NAMESPACE`.
3. Rerunning is safe: an existing Secret is reused, never regenerated, so the hash stays the same.

The client (id/route `labelhive`, roles `admin`+`labeler`, `/login/oauth2/code/cloudstack`) matches what cloud-stack's
`deploy/labelhive/deploy.sh` registers, so either path yields the same client.

## Secret handling

The secret goes from `openssl` through a pipe to `kubectl --from-file=/dev/stdin`: never a variable, argument,
output line or ssh payload. The script refuses to run under `bash -x`.

## Checks

```sh
./test-register-access-app.sh /path/to/cloud-stack   # stub kubectl/ssh/openssl; snippets need a cloud-stack checkout
./check-snippets.sh /path/to/cloud-stack             # runs cloud-stack's cmd/infraedit on a temp copy of its inventory
```

## Tools

The script needs `openssl`, `base64`, `ssh`, `tr`, `cut`, `head` and your `KUBECTL`, and checks for them before it
changes anything. It hashes with `sha256sum`, else `shasum -a 256` (macOS), else `openssl dgst`. `jq` is not needed.
`test-register-access-app.sh` runs the script with a PATH of one directory holding stubs and symlinks to those tools,
so it passes the same on Linux and macOS.
