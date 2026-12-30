# Setup

## Required tools

| Tool | Version | Install (macOS) | Notes |
|---|---|---|---|
| JDK | 25 | `brew install --cask temurin@25` | Gradle's toolchain needs a JDK 25 it can find; it does not download one. |
| Docker | Desktop with Compose v2 | https://docs.docker.com/get-docker/ | Runs PostgreSQL and Redis. |
| make | any (3.81 works) | `xcode-select --install` | |

Gradle itself is not needed: use `./gradlew` (the wrapper, Gradle 9.9.4,
checksum pinned in `gradle/wrapper/gradle-wrapper.properties`).

Later phases also need `kind`, `kubectl`, `helm` (Phase 8) and `k6`
(Phase 8): `brew install kind kubectl helm k6`.

Run `make tools` to check everything. It exits non-zero if a required tool
is missing, or if the Docker daemon doesn't answer within 10 seconds.

## First run

```bash
git clone <repo-url> flagpole && cd flagpole
make tools
make up      # PostgreSQL 18 on 127.0.0.1:5432, Redis 8 on 127.0.0.1:6379
make build
```

`make down` stops the containers and keeps their data volumes. To delete
the data too: `docker compose -f deploy/compose.yaml down -v`.

## Running the server

`make up`, then `make server` in its own terminal; `make demo-api` walks a
flag through its life. The integration tests start their own throwaway
Postgres with Testcontainers, so `make test` needs Docker running but not
`make up`. `make test-unit` runs only the tests that don't need Docker.

## Trying the SDK from another app

`make publish-local` puts the SDK in `~/.m2`; the README shows how an app
imports it. Run it again after changing the SDK, then rebuild the app.
`make measure` measures the server and the SDK in a throwaway database.

## Formatting

Java code follows google-java-format, checked by Spotless as part of
`make build` and `make lint`. Fix formatting with `./gradlew spotlessApply`.

## Troubleshooting

- **`make tools` says the Docker daemon did not answer.** Restart Docker
  Desktop (Docker menu → Restart) and wait until it shows "Engine running".
- **Gradle says no compatible toolchain was found for Java 25.** Install
  JDK 25 (above). On macOS, `/usr/libexec/java_home -v 25` must print a path.
- **Port 5432 or 6379 is already in use.** Set `POSTGRES_PORT` or
  `REDIS_PORT` before `make up`, e.g. `POSTGRES_PORT=55432 make up`.
