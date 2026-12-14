# FlagPole

FlagPole is a feature flag service written in Java. Teams define flags with
targeting rules (user id, app version, platform, location, percentage
rollouts), change them from a dashboard, and applications evaluate them
locally through an SDK that receives changes in real time. A demo
calculator adds two numbers when its flag is off and multiplies them when
it is on. See [docs/design.md](docs/design.md) for the design and
[docs/plan.md](docs/plan.md) for the build plan.

> Status: Phase 0 (project skeleton). The services start but do nothing yet.

## Quick start

You need JDK 25, Docker and make; `make tools` checks them and prints install
hints. Full setup: [docs/setup.md](docs/setup.md).

```bash
make tools   # check required tools
make up      # start PostgreSQL and Redis (deploy/compose.yaml), wait until healthy
make test    # run all tests
make build   # compile, check formatting, run all checks, build jars
make down    # stop PostgreSQL and Redis
```

`make help` lists every target.

## Modules

| Module | What it is |
|---|---|
| `flagpole-core` | Flag model, evaluator, bucketing, validator. No runtime dependencies (the build enforces it). |
| `flagpole-server` | Spring Boot service: admin API, snapshot API, SSE stream, dashboard. |
| `flagpole-sdk-java` | Client library. Depends only on `flagpole-core` and Jackson (the build enforces it). |
| `demo-calculator` | Spring Boot demo app that uses the SDK. |

## Configuration

All configuration is through environment variables.

| Variable | Default | Used by |
|---|---|---|
| `SERVER_PORT` | `8080` | flagpole-server |
| `SERVER_ADDRESS` | `127.0.0.1` | flagpole-server (no authentication yet: keep it local) |
| `DEMO_PORT` | `8081` | demo-calculator |
| `DEMO_ADDRESS` | `127.0.0.1` | demo-calculator |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | `flagpole` | deploy/compose.yaml |
| `POSTGRES_PORT` | `5432` | deploy/compose.yaml (host port) |
| `REDIS_PORT` | `6379` | deploy/compose.yaml (host port) |

## License

[MIT](LICENSE)
