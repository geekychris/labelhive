# LabelHive — sign-in and access

## Two ways to sign in

Every profile except `debug` signs users in one of two ways, chosen by the settings:

| Settings | Sign-in |
|---|---|
| `OIDC_ISSUER` set | **OpenID Connect** against that provider. Local accounts are **off** unless `LOCAL_LOGIN_ENABLED=true`. |
| `OIDC_ISSUER` unset | **Standalone**: local username and password accounts. `LOCAL_LOGIN_ENABLED` has no effect (a warning is logged if it is `false`). |

`GET /login` is the one entry point: a username/password form when local
accounts are on, a "Sign in with `<provider host>`" link when OIDC is on,
both when both, and a straight redirect to the provider when OIDC is the
only way in. The SPA and every unauthenticated browser request go there.

## OpenID Connect

Authorization code flow with PKCE (S256) and a confidential client (Spring
registration id `oidc`). Deployments run the `deployed` profile.

| Env var | Required | |
|---|---|---|
| `OIDC_ISSUER` | for OIDC | The provider's issuer URL. Empty = OIDC off. The discovery document's `issuer` and the ID token's `iss` must equal it. |
| `OIDC_CLIENT_ID` | with an issuer | No default. |
| `OIDC_CLIENT_SECRET` or `OIDC_CLIENT_SECRET_FILE` | with an issuer | From a Kubernetes Secret (`secretKeyRef`) or a mounted file (the file wins; its trailing newline is trimmed). |
| `OIDC_BACKCHANNEL_URL` | no (= issuer) | Origin for server-to-server calls (the token and key endpoints are moved onto it, path kept), e.g. a name pods can resolve when the public one is not reachable from the cluster. |
| `OIDC_SCOPES` | no | Space or comma separated; default `openid profile email`; `openid` is always sent. |
| `OIDC_ROLE_CLAIM` | no | The ID token claim that lists the user's roles; default `roles`; a dotted path such as `realm_access.roles` is allowed. |
| `OIDC_ROLE_MAP` | no | `providerRole=appRole[,...]`, app role `admin` or `labeler`; see Roles. |
| `DB_PASSWORD` | yes | no default anywhere; `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER` as before |

The app starts with the provider down: the endpoints come from the issuer's
discovery document (`<issuer>/.well-known/openid-configuration`), fetched on
the first sign-in. A failure is remembered for 5 seconds, then retried; in the
meantime starting a sign-in answers `503` "Sign-in is temporarily unavailable"
and logs `signin unavailable reason=discovery_failed`. A provider that
advertises PKCE methods without `S256` is refused. There is no userinfo call:
the claims are read from the ID token.

**Redirect URI** `{baseUrl}/login/oauth2/code/oidc`, where `{baseUrl}`
is the public name the proxy forwards (`server.forward-headers-strategy=framework`;
the frontend nginx passes `X-Forwarded-Host`/`-Proto` on unchanged). Register
the client with `https://<public name>/login/oauth2/code/oidc`. (Before CS-277
the id was `cloudstack`; a provider that still lists the old path should keep
both until every instance runs this version.)

**Following the request's port.** When the app is reached on an explicit
non-443 https port (e.g. `https://app.example.com:8443`), the authorization and
end-session URLs get the same port, because the provider is assumed to sit
on the same proxy. (`PortFollowingAuthorizationRequestResolver`,
`PortFollowingLogoutSuccessHandler`.)

## Local accounts

Rows of `app_user` with a BCrypt `password_hash` and a role. Rows made by an
OIDC sign-in (hash `!oidc`) never sign in locally, and an OIDC identity never
takes over a row with a local password: a sign-in whose username matches one is
refused (`username_conflict`).

On start, if no local account can sign in, an admin is created:
`LOCAL_ADMIN_USERNAME` (default `admin`) with `LOCAL_ADMIN_PASSWORD` (or
`LOCAL_ADMIN_PASSWORD_FILE`, at least 10 characters). With no password
configured, a random one is generated and **logged once** at WARN (set the
variable to avoid putting a password in the log). The line is in clear text, so
if logs are shipped off the host, set the variable (or change the password
right after the first sign-in) rather than rely on the generated one. An existing account is never
changed. An admin adds more accounts with
`POST /api/admin/local-users {"username","password","role":"admin|labeler"}`.
There is no sign-up, reset, lockout or MFA yet.

## Sign-in log

One line per sign-in and per refusal, logger `com.datalabel.signin`, never a
token or password:

```
signin ok mode=oidc sub=<sub> user=<name> role=ADMIN
signin refused mode=oidc reason=no_role sub=<sub> user=<name>
signin refused mode=local reason=bad_credentials sub=- user=<name>
signin unavailable reason=discovery_failed
```

### Roles

The role claim (`OIDC_ROLE_CLAIM`) lists the user's provider roles; `OIDC_ROLE_MAP`
turns them into this app's two roles. With no map the provider's names are
the app's names (`admin`, `labeler`). Once a map is set it **replaces** that
default (so `OIDC_ROLE_MAP=site-admin=admin,annotator=labeler` grants nothing
to a plain `admin`); names are compared case-insensitively and a bad entry stops
the app from starting.

| App role | Authorities | Stored role (`app_user.role`) | Can |
|---|---|---|---|
| `admin` | `ROLE_ADMIN`, `ROLE_WORKER` | `ADMIN` | everything: jobs, units, reports, concerns, gold, MCP |
| `labeler` | `ROLE_LABELER`, `ROLE_WORKER` | `WORKER` | list jobs, work tasks (`/api/jobs/*/tasks/**`), raise concerns |

A sign-in with no mapped role is refused (403 page "no LabelHive role", no
session, one `signin refused` log line); the provider normally stops such users before that. The provider is
authoritative: the app-side role is rewritten on every sign-in.

### Users

The app keeps a row per user in `app_user` (judgments, trust and gold
attribution point at it). On first sign-in it is created, keyed by the
token's `sub` (`app_user.oidc_subject`, migration V8) with
`username = preferred_username`; a later sign-in follows a changed username.
A row left by an earlier OIDC sign-in with the same username and no subject
is adopted; a username already linked to another `sub`, or held by a local
password account (e.g. a seeded demo user), is refused.

### Access rules

| Path | Who |
|---|---|
| `/actuator/health`, `/login` | anyone (probes, sign-in page) |
| `/api/me`, `/api/auth/me` | any signed-in user |
| `GET /api/jobs`, `/api/jobs/*/tasks/**` | admin, labeler |
| every other `/api/**` | admin |
| `/sse`, `/mcp/**` (MCP) | admin |
| anything else | signed in |

Unauthenticated API and MCP calls get **401**; the SPA reacts to a 401 by
sending the browser to `/login`. Other browser navigation is redirected
there directly.

`GET /api/me` → `{"username":"alice","roles":["labeler"],"sub":"pau_…","name":…,"email":…,"id":12,"role":"WORKER","debug":false}`
(401 when not signed in). The header shows the user, their roles and a
**Sign out** button: `POST /logout` (CSRF token) ends the local session, then
RP-initiated logout at the provider (which also ends the site-wide sign-in),
back to `{baseUrl}/`.

**CSRF:** on, cookie-based (`XSRF-TOKEN` → `X-XSRF-TOKEN` header, or `_csrf`
on the sign-out form). The MCP endpoints are exempt (clients can't fetch a
token); they are admin-only and the session cookie is `SameSite=Lax`.

Identity headers a proxy may add are not used. The old `X-User-Id` header is ignored outside `debug`, and the
frontend nginx strips it.

### API tokens for service callers

Two kinds of `Authorization: Bearer <your-api-key>` token exist. Only the SHA-256 of a token is stored; the plaintext is shown once.

| Scope | Issued by | May |
|---|---|---|
| `JOB_READ` (default) | `POST /api/jobs/{id}/tokens` (admin session) | `GET` under its own job only (units, export, results, `results?since=`), never `/tasks` or `/tokens` |
| `SERVICE` | `POST /api/tokens` `{"name":"survey-app"}` (admin session) | `POST /api/jobs` (create a job), and **only on jobs that token created**: `GET /api/jobs/{id}`, `GET /api/jobs/{id}/units[/{unit}]`, `POST /api/jobs/{id}/units/bulk`, `POST /api/jobs/{id}/units/archive`, `POST /api/jobs/{id}/units/unarchive`, `GET /api/jobs/{id}/results` (also `?since=` for the judgment feed) |

A `SERVICE` token gets **403** on every other route (tasks, `/api/tokens`, users, admin, clone, update, delete, `/export`) and on
jobs created by someone else or by an admin. A revoked or unknown token gets **401**. Revoke with `DELETE /api/tokens/{id}`.
`/api/tokens` is reachable with an admin session only, never with a bearer token.

CSRF is not required when the request carries a bearer token (`Authorization: Bearer <your-api-key>`): there is no cookie to ride on. Cookie-session
requests still need the CSRF token.

This is how the survey app (questionare_server) talks to LabelHive: an admin issues one `SERVICE` token and gives it to the survey app
as `LABELHIVE_API_TOKEN`. See the survey app's `docs/LABELING.md`.

#### Worker identity in `/results?since=`

SURVEY-5 decided that the consensus `/results` carries no worker identity and that `/export` is denied to `SERVICE` tokens. The
incremental feed does not reopen that by default:

* Every row has `worker`: an opaque, stable, per-job pseudonym, `hex(HMAC-SHA256(server secret, jobId + ":" + userId))[0..16)`. The same
  worker has the same value for the whole job and an unrelated value in every other job, so a caller can group a worker's answers within a
  job but cannot recognise them across jobs or learn who they are.
* `worker_sub` and `worker_username` are present **only** for (a) a signed-in admin session, and (b) an API token created with
  `includeWorkerIdentity: true`. The flag is explicit and defaults to `false`; it is accepted by both token-create calls
  (`POST /api/tokens` and `POST /api/jobs/{id}/tokens`), echoed in the token summary, and anything other than a JSON boolean is a 400.
  Stored in `api_token.include_worker_identity` (V13). Existing tokens keep `false`.
  `worker_oidc` (boolean) is added next to them and says what `worker_sub` is: `true` means `worker_sub` is the user's OIDC
  (identity-provider) subject; `false` means the user is a local account, `worker_sub` is **null**, and only `worker_username` identifies
  them. A username is never placed in `worker_sub`, because an admin can create a local account named like another app's OIDC subject.
  `/export` follows the same rule: identity rows carry `worker_oidc` and `worker_sub` beside `userId` / `username`; pseudonymised rows are unchanged.
  **Compatibility (SURVEY-15):** `worker_sub` used to fall back to the username for local accounts; it is now null for them. AmiWest
  (AMIWEST-24) is the only known consumer and agreed to this change.
  AmiWest's token sets it because it records who labelled what: `POST /api/tokens {"name":"amiwest","includeWorkerIdentity":true}`.
* Tokens carry `ROLE_ADMIN` only so the route rules match; the feed decides on the *kind* of authentication, not the role.
* The pseudonym key is `datalabel.feed.pseudonym-secret` (env `LABELHIVE_FEED_SECRET`). If it is blank, a random key is generated on first
  use and kept in the `server_secret` table, so it is stable across restarts and replicas. Rotating it changes every pseudonym.
  Never log it. If it is set after a secret was already generated, every pseudonym changes.

**`/export` and per-worker reports.** The same rule covers `GET /api/jobs/{id}/export` and the per-worker reports
(`/reports/agreement`, `/reports/monitor`). A read-only (`JOB_READ`) token can reach these on its job, so without
`includeWorkerIdentity` it gets the per-job `worker` pseudonym (the same value as in `/results?since=`; `GET /units` shows `promotedBy`)
instead of `userId`, `username` and `promotedByUserId`. With the flag, and for admin sessions, the real identities are returned as
before. `SERVICE` tokens are still denied `/export`. `GET /reports/worker/{userId}/gold-mistakes` is keyed by the real user id,
so it returns 403 unless the caller may read identities (admin session or a token with the flag).

### Account API tokens (read-only or read-write, acting as a user)

For the Python SDK, the MCP server, Data Steward and other services that need to act as a user on a deployed (OIDC) or
standalone (local accounts) instance. They are accepted on `/api/**` (including `/api/jobs/{id}/export` and
`/api/jobs/{id}/reports/*`) with `Authorization: Bearer <your-api-key>`. Only the SHA-256 is stored; the plaintext is shown once.

| Scope | Issued by | Allowed |
|---|---|---|
| `READ_ONLY` | an admin session: `POST /api/account-tokens` `{"name":"steward","scope":"READ_ONLY"}` | `GET`/`HEAD` on `/api/**` that the owner's role allows (jobs, units, results, `/export`, `/reports/*`). **Never** the task feed (`/api/jobs/{id}/tasks/**`): fetching a task records an assignment, so it is not read-only. Every write is **403**. |
| `READ_WRITE` | same, `"scope":"READ_WRITE"` | every method on `/api/**` that the owner's role allows, and `/sse` and `/mcp/**` when the owner is an admin |

* **Owner and role.** The request is authenticated as the token's owner, with the owner's **current** role read on every request
  (an admin demoted to a labeler loses admin routes at once; a deleted owner makes the token **401**). `ownerUserId` is optional and
  defaults to the issuing admin; set it to a dedicated service account so the token does not run as a person.
* **Expiry.** `expiresInDays` is 1..365 and defaults to **90**. An expired, revoked, unknown or malformed token is **401**.
* **Session-only routes.** No bearer token (of any kind) can reach token management (`/api/tokens`, `/api/account-tokens`,
  `/api/jobs/{id}/tokens`) or `/api/admin/**`: **403**. A leaked token cannot mint more access or users.
* **Worker identity.** As for the other tokens, `/export`, `/reports/*` and the units carry the per-job pseudonym unless the token was
  issued with `"includeWorkerIdentity": true` (and `gold-mistakes` is then allowed).
* **No session, no CSRF.** A bearer request never creates a session and does not need the CSRF token.
* **Manage.** `GET /api/account-tokens` lists tokens (never the token or hash). `DELETE /api/account-tokens/{id}` revokes (idempotent,
  204; the first revocation time and actor are kept). Both are admin-session only. Stored in `api_token` (V15): `owner_user_id`,
  `created_by_user_id`, `revoked_by_user_id`, `expires_at`. Rolling the code back needs account-token rows deleted first, because the old
  CHECK constraint rejects them.
* **Audit.** Logger `com.datalabel.audit`, one `key=value` line each for token created and revoked (token id, scope, owner, actor), a
  refused token (`reason=invalid|revoked|expired|owner_missing`, token id when known) and a 403 (token id, scope, method, cleaned path).
  Never the token or its hash. The `debug` profile ignores `Authorization` completely (identity still comes from `X-User-Id`).

Use it:

```bash
curl -H "Authorization: Bearer $LABELHIVE_API_KEY" https://labelhive.example/api/jobs
```

* **Python SDK:** `LabelHive("https://labelhive.example", token=os.environ["LABELHIVE_API_KEY"])`, or set `LABELHIVE_API_KEY` (legacy alias `LABELHIVE_TOKEN`; an explicit `token=` wins).
* **MCP:** the in-process server (`/sse`, `/mcp`) accepts a `READ_WRITE` token whose owner is an admin; send the same header from the
  MCP client's HTTP headers setting. A `READ_ONLY` token is refused (tool calls write).
* **Data Steward** (`LABELHIVE_*` connector, GET-only Bearer over https): create a `READ_ONLY` token and give it as its token.

**Rolling back.** Migration `V15` only adds nullable columns and widens a CHECK constraint, so the previous build still starts and
keeps serving `JOB_READ` and `SERVICE` tokens. It does not know the `READ_ONLY`/`READ_WRITE` scopes and answers `500` to an account
token. Before rolling the code back, delete those rows (`DELETE FROM api_token WHERE scope IN ('READ_ONLY','READ_WRITE');`).

## Local development: the `debug` profile

No sign-in. Identity comes from the `X-User-Id` header (numeric id or
username; the UI header has a user switcher) and defaults to the seeded
`demo` admin; the demo seeder creates `demo` (admin) and `alice`, `bob`,
`carol` (workers) plus six jobs.

It cannot leak into a deployment: the app **refuses to start** with the
`debug` profile when `OIDC_ISSUER` is set or the `deployed`/`prod` profile
is active (`DebugSecurityConfig`). The old `datalabel.debug-auth` /
`DATALABEL_DEBUG_AUTH` switch is gone; only the profile turns it on.
There is no HTTP basic in any profile.

## Local sign-in limits

`POST /login` has no lockout or rate limit; put the instance behind a proxy
that limits it if it is exposed. Demo rows seeded with a BCrypt password can
sign in whenever local sign-in is on, so keep `datalabel.demo.seed-on-startup`
false in a deployment (the `deployed` profile already does). Prefer
`LOCAL_ADMIN_PASSWORD(_FILE)` over the generated, logged password.

Bearer requests whose path contains `%`, `;`, a backslash or `//` are refused with 403, so an encoded path such as `/api/%74okens` cannot reach token management. The token controllers also reject bearer callers themselves.
