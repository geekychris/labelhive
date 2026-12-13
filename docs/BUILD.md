# LabelHive — build

## Prerequisites
- Java 21
- Maven 3.9+
- Node 23 / npm 11
- Docker (for Postgres + image builds)

## Local build

```sh
# Backend (compile + tests)
cd backend
mvn test

# Frontend (typecheck + tests)
cd ../frontend
npm install
npm test

# Python SDK (editable install)
cd ../sdk/python
pip install -e .
```

## Integration tests

`mvn verify` runs the `*IT` classes (Failsafe) against a real Postgres, each with a fresh `it_*` schema:

1. If `SPRING_DATASOURCE_URL` is set (plus `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD`, as exported by `pg-dev-up`, or derived by `scripts/ci-pg-env.sh` from the `postgres-server` pack / the URL `pg-dev-up` prints), that server is used and no container is started.
2. Otherwise `TEST_DATABASE_URL` (or `DATABASE_URL_TEST` / `CLOUDWS_TEST_DATABASE_URL`), the `postgres-server` pack's `postgres://user:pass@host:port/db` URL.
3. Otherwise, if Docker is reachable, a shared `postgres:16-alpine` Testcontainer is started.
4. Otherwise an embedded Postgres 16 (zonky `embedded-postgres`, run as the current user in a temp directory, stopped when the test JVM exits). This is what Jenkins pr-check and agent workspaces use: they have neither a datasource nor Docker. `LABELHIVE_IT_EMBEDDED_PG=off` turns it off.
5. With none of these (or the embedded server failing to start): in CI (`CI=true`, which `cloudstack.build.yaml` sets) the ITs **fail** with a message saying so; outside CI every `*IT` class is skipped with that message (`PostgresAvailableCondition`, before the class initialises).

## Container images

```sh
docker build -t labelhive/backend:latest  -f backend/Dockerfile  backend
docker build -t labelhive/frontend:latest -f frontend/Dockerfile frontend
```

## Devportal builds

```python
mcp__devportal__kick_build(assetId="labelhive", commandName="build")
mcp__devportal__list_builds(assetId="labelhive")
mcp__devportal__get_build_log(buildId=<id>)
```
