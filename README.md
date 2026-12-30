# FlagPole

FlagPole is a feature flag service written in Java. Teams define flags with
targeting rules (user id, app version, platform, location, percentage
rollouts), change them from a dashboard, and applications evaluate them
locally through an SDK. See [docs/design.md](docs/design.md) for the design and
[docs/plan.md](docs/plan.md) for the build plan.

> Status: Phase 5 done: people change flags in the dashboard, and apps follow
> them in real time through the Java SDK, also across several servers.
> Login, roles and SDK keys come next (Phase 5A).

## Quick start

You need JDK 25, Docker and make; `make tools` checks them and prints install
hints. Full setup: [docs/setup.md](docs/setup.md).

```bash
make tools   # check required tools
make up      # start PostgreSQL and Redis (deploy/compose.yaml), wait until healthy
make server  # server and dashboard on http://127.0.0.1:8080 (in its own terminal)
make replicas # two servers behind HAProxy on http://127.0.0.1:8090
make demo-api # with the server running: a flag's whole life with curl
make publish-local # put the SDK in ~/.m2 for other projects on this machine
make test-ui # the dashboard's JavaScript tests (needs Node)
make test    # run all tests (needs Docker; `make test-unit` doesn't)
make build   # compile, check formatting, run all checks, build jars
make bench   # evaluation benchmarks (JMH, about 3 minutes)
make down    # stop PostgreSQL and Redis
```

`make help` lists every target.

## Modules

| Module | What it is |
|---|---|
| `flagpole-core` | Flag model, evaluator, bucketing, validator. No runtime dependencies (the build enforces it). |
| `flagpole-json` | The flag model's JSON mapping, shared by the server and the SDK. |
| `flagpole-server` | Spring Boot service: admin API, snapshot API, SSE stream, dashboard. |
| `flagpole-sdk-java` | Client library. Depends only on `flagpole-core`, `flagpole-json` and Jackson (the build enforces it). |

## The dashboard

With `make server` running, open http://127.0.0.1:8080 and type your name at
the top right (it appears in the history). From there you can:

- create projects and flags, and copy the SDK lines for a flag into your app;
- choose named users, build rules, roll out to a percentage, and try what a
  user would get;
- switch a flag off for everyone (the kill switch);
- see who changed what, compare versions and go back to one.

`prod` is shown in red and asks before every save. If someone else saves
while you are editing, your edits are kept and combined with theirs.

## The admin API

Flags belong to a project (`default` always exists; `POST /api/v1/projects`
creates more) and have a configuration per environment (`dev`, `prod`).

```bash
API=http://127.0.0.1:8080/api/v1/projects/default
curl $API/flags?env=dev                      # list
curl $API/flags/calc-multiply                # one flag, with versions
curl -X POST $API/flags/calc-multiply/environments/dev/toggle \
  -H 'Content-Type: application/json' -H 'X-Actor: me' -d '{"enabled": false}'
curl $API/flags/calc-multiply/audit          # who changed what, from and to which version
curl $API/flags/calc-multiply/environments/dev/versions/1   # any old version
```

Edits send `If-Match` with the version they were based on, and get `409` if
someone else changed it first. Errors are problem details (RFC 9457); a bad
flag lists every problem with its path. All endpoints:
[design section 9](docs/design.md#9-apis). To undo a change, `PUT` an old
version's `config` again.

At startup the server creates the flags in `flags/*.json` that don't exist
yet, in the `default` project. It never overwrites one. The files are
optional: flags are normally created through the API or the dashboard.

There is no login yet, so keep the server on localhost (Phase 5A adds it).

## Using the SDK in your app

Needs Java 21 or newer. Until it is published (Phase 5A), run
`make publish-local` here first, then in your app's `build.gradle.kts`:

```kotlin
repositories {
    mavenLocal { content { includeGroup("io.github.yashhkataria.flagpole") } }
    mavenCentral()
}
dependencies {
    implementation("io.github.yashhkataria.flagpole:flagpole-sdk-java:0.1.0-SNAPSHOT")
}
```

Create one client when the app starts, share it, and close it at the end:

```java
FlagPoleClient flags = FlagPoleClient.builder()
    .baseUrl("http://127.0.0.1:8080").project("default").environment("dev")
    .build();                              // waits up to 5 s for the first flags

EvalContext user = EvalContext.builder("user-42")
    .attribute("city", "Delhi").attribute("appVersion", "5.12.0").build();

long result = flags.boolVariation("calc-multiply", user, false) ? a * b : a + b;
```

**Attributes are yours.** Pass any key you want to use in rules, as text, a
number, true/false or a location (`.attribute("home", 28.46, 77.03)`), and
spell it exactly the same in the dashboard: a typo isn't an error, the rule
just doesn't match. These values never leave your app: the SDK checks the
rules in memory and only ever asks the server for the flags.

The last argument is the answer when there is no other: the flag doesn't
exist, or the server couldn't be reached yet. Checking a flag never throws
and never waits for the network. Changes arrive by themselves, within
milliseconds on one machine. If the server goes down, the app keeps the
last flags it had (`flags.state()` says `STALE`). `boolVariationDetail`
also says why, and `onFlagChange` tells you when a flag changes. More:
[design section 10](docs/design.md#10-java-sdk).

## The evaluation engine

`flagpole-core` answers "which variation does this user get, and why?",
following [design section 4](docs/design.md#4-evaluation):

```java
PreparedFlag prepared = PreparedFlag.prepare(flag, devConfig);   // once per change
EvalContext ctx = EvalContext.builder("user-42")
    .attribute("platform", "android").attribute("appVersion", "5.12.0").build();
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
| `POSTGRES_HOST` | `localhost` | flagpole-server |
| `POSTGRES_POOL_SIZE` | `10` | flagpole-server (database connections) |
| `FLAGPOLE_SEED_DIR` | `flags` | flagpole-server (seed files) |
| `FLAGPOLE_SNAPSHOT_REFRESH_INTERVAL` | `5s` | flagpole-server (how often it catches up from the change log) |
| `REDIS_HOST` | `localhost` | flagpole-server (tells other servers about changes; optional) |
| `FLAGPOLE_STREAM_MAX_CONNECTIONS` | `5000` | flagpole-server (open streams, about 120 KB of memory each) |
| `FLAGPOLE_STREAM_PING_INTERVAL` | `15s` | flagpole-server (SDKs give up after 45 s of silence) |
| `FLAGPOLE_STREAM_MAX_AGE` | `30m` | flagpole-server (streams are renewed after about this long) |
| `FLAGPOLE_EVENT_RETENTION` | `7d` | flagpole-server (how long change events are kept) |
| `FLAGPOLE_EVENT_CLEANUP_INTERVAL` | `1h` | flagpole-server |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | `flagpole` | deploy/compose.yaml, flagpole-server |
| `POSTGRES_PORT` | `5432` | deploy/compose.yaml (host port), flagpole-server |
| `REDIS_PORT` | `6379` | deploy/compose.yaml (host port), flagpole-server |
| `PROXY_PORT`, `REPLICA_A_PORT`, `REPLICA_B_PORT` | `8090`, `8091`, `8092` | `make replicas` |

## License

[MIT](LICENSE)
