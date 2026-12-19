# FlagPole

FlagPole is a feature flag service written in Java. Teams define flags with
targeting rules (user id, app version, platform, location, percentage
rollouts), change them from a dashboard, and applications evaluate them
locally through an SDK that receives changes in real time. A demo
calculator adds two numbers when its flag is off and multiplies them when
it is on. See [docs/design.md](docs/design.md) for the design and
[docs/plan.md](docs/plan.md) for the build plan.

> Status: Phase 1 done: the evaluation engine (`flagpole-core`). The server,
> SDK and demo start but don't serve flags yet (Phases 2 and 3).

## Quick start

You need JDK 25, Docker and make; `make tools` checks them and prints install
hints. Full setup: [docs/setup.md](docs/setup.md).

```bash
make tools   # check required tools
make up      # start PostgreSQL and Redis (deploy/compose.yaml), wait until healthy
make test    # run all tests
make build   # compile, check formatting, run all checks, build jars
make bench   # evaluation benchmarks (JMH, about 3 minutes)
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

## The evaluation engine

`flagpole-core` answers "which variation does this user get, and why?",
following [design section 4](docs/design.md#4-evaluation):

```java
PreparedFlag prepared = PreparedFlag.prepare(flag, devConfig);   // once per change
EvalContext ctx = EvalContext.builder("user-42")
    .platform("android").appVersion("5.12.0").location(28.45, 77.02).build();
EvaluationResult r = Evaluator.evaluate(prepared, ctx, BoolValue.FALSE);
// r.value(), r.variationKey(), r.reason() (e.g. RULE_MATCH android-beta)
```

It never throws: a missing, archived or invalid flag returns the caller's
default with a reason. `Validator.validate(...)` lists every problem in a
flag with its path, e.g. `rules[1].conditions[0].operator: unknown operator
"regex"`.

**Bucketing vectors.** [`testdata/bucketing-vectors.json`](testdata/bucketing-vectors.json)
holds 64 inputs with the bucket every SDK must compute (and 10 raw
MurmurHash3 hashes). The expected values come from an independent
implementation, the Python `mmh3` package, via
[`scripts/gen-bucketing-vectors.py`](scripts/gen-bucketing-vectors.py).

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
