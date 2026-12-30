# FlagPole build plan

Each phase ends with something that works end to end, and passes the phase
gate in CLAUDE.md (tests, docs, notes.md entry, commit and `phase-N` tag).
Section numbers refer to docs/design.md.

---

## Phase 0: Project setup

**Goal:** an empty but complete skeleton that builds and tests.

**Build**
- Gradle multi-module build (Kotlin DSL, wrapper, version catalog):
  `flagpole-core`, `flagpole-server`, `flagpole-sdk-java`,
  `demo-calculator` (taken out again in Phase 3). Java 25 toolchain. Look up the latest stable Spring
  Boot 4.x and Gradle versions; don't guess.
- `deploy/compose.yaml` with PostgreSQL and Redis (pinned image tags,
  health checks, named volumes).
- `Makefile`: `help`, `tools` (checks java, docker, make, and later kind,
  kubectl, helm, k6; prints install hints), `up`, `down`, `test`, `build`.
- `scripts/check-tools.sh`, `.gitignore`, `.editorconfig`, LICENSE.
- Formatting: ask before adding a formatter plugin (proposal: Spotless
  with google-java-format).
- GitHub Actions: build and test on push.
- Docs: README (one paragraph and quick start), docs/setup.md,
  docs/notes.md with the template, `flags/` with `calc-multiply.json` from
  design section 3.

**Done when:** `make tools`, `make up`, `make test` and `make build` all
work from a fresh clone; CI is green.

**Interview angle:** why a multi-module build (the SDK must not depend on
Spring).

---

## Phase 1: Evaluation engine (flagpole-core)

**Goal:** the heart of the system as a pure, fully tested library.

**Build**
- Model records: `Flag`, `Variation`, `EnvironmentConfig`, `Rule`,
  `Condition`, `Serve` (sealed: `ServeVariation`, `ServeRollout`),
  `WeightedVariation`, `EvalContext`, `EvaluationResult`, `Reason`
  (sealed, with `ErrorKind`).
- `Operators`: every operator in design section 5, including a SemVer 2.0
  parser/comparator and haversine distance.
- `MurmurHash3` (x86_32) and `Bucketer` (section 6).
- `Evaluator.evaluate(flag, config, context, default)` following section 4
  exactly; never throws.
- `Validator`: structural checks and limits (section 5), returning a list
  of `{path, message}` errors, e.g. `rules[1].conditions[0].operator:
  unknown operator "regex"`.
- `testdata/bucketing-vectors.json`: at least 50 cases, including
  non-ASCII user ids; a test loads it.
- JMH benchmark module or source set: `make bench`.

**Tests (table-driven)**
- Every evaluation step and reason; first matching rule wins; missing
  attributes; `negate`; wrong type; missing bucket key.
- Each operator's edge cases (semver pre-releases, `1.10.0 > 1.9.0`,
  radius at the boundary, empty values).
- Bucketing: sticky, independent across flags, monotonic ramp (10% → 20%
  keeps the first 10%), distribution within ±0.5 points over 100,000 ids.
- Validator: each limit and each malformed shape.

**Done when:** all tests pass and the benchmark is recorded.

**Measure:** ns per evaluation for the demo flag (target < 1 µs) and for a
flag with 100 rules; allocations per evaluation.

**Interview angle:** consistent hashing for sticky rollouts; why
monotonic ramps matter; why there's no regex operator.

---

## Phase 2: Server, storage and admin API

**Goal:** flags live in Postgres and can be managed over HTTP.

**Build**
- Projects: every flag and environment belongs to one; `default` exists
  from the start (design section 3).
- `flagpole-json` module: the model's JSON mapping, shared by the server
  and the SDK.
- Flyway migrations for design section 7, seeding `dev` and `prod`.
- `store` package with `JdbcClient`: the write path from section 7
  (environment row lock, version check, change event, audit, all in one
  transaction).
- Admin API from section 9 (everything except Phase 6 endpoints), with
  `If-Match` and `409`, `X-Actor`, problem details, request ids in logs.
- `POST /evaluate` using flagpole-core.
- Seed loader for `flags/*.json` (create if missing, never overwrite) and
  `GET /export` / `POST /import`.
- In-memory snapshot per environment, refreshed from `change_events`
  (polling every 5 s for now; Redis comes in Phase 5).
- Snapshot API `GET /sdk/v1/projects/{project}/environments/{env}/flags`
  with `ETag`/`304`.
- Scheduled cleanup of old `change_events`.

**Tests:** Testcontainers integration tests: concurrent edits (two
threads, one gets 409); sequence numbers gap-free and in commit order
under 20 concurrent writers; projects don't see each other's flags;
audit versions before/after; seed is idempotent;
validation errors come back as problem details with paths.

**Done when:** with `make up` and `make server`, a curl script creates a
flag, edits it, toggles it, reads its audit log and evaluates it.

**Measure:** write latency p50/p99 for a config update; snapshot size and
response time with 1,000 flags.

**Interview angle:** why a per-environment sequence under a row lock
instead of `bigserial` (the commit-order gap); optimistic vs pessimistic
locking, and where each is used here.

---

## Phase 3: Java SDK (polling), tested from an outside app

**Goal:** an app changes behaviour when a flag changes, with no redeploy.

**Build**
- `flagpole-sdk-java`: builder, `boolVariation`, `stringVariation`,
  `*VariationDetail`, `onFlagChange`, states, init timeout, polling with
  `If-None-Match`, atomic snapshot swap, `close()` (design section 10;
  streaming comes in Phase 5).
- Server: refresh right after a save; an ETag that depends on the content.
- `make publish-local`: the SDK as a library other projects can import.
- A calculator outside this repository that imports it (design section 12).

**Tests:** SDK against a fake server (JDK `HttpServer` in tests): defaults
while the server is down, `STALE` keeps old data, `304` handling, a server
that hangs or sends nonsense, no exceptions from variation methods, change
listeners fire once per change. SDK against the real server: each targeting
path (target, each rule, fallthrough, kill switch).

**Done when:** changing `calc-multiply` with curl flips the outside app's
`/calculate` from 7 to 12 within one poll interval, and stopping the server
doesn't break it.

**Measure:** time from the admin write to the SDK's change at a 1 s poll;
SDK memory with 1,000 flags.

**Interview angle:** why evaluate locally instead of calling the server
per check; designing an SDK that can never take down its host.

---

## Phase 4: Dashboard

**Goal:** everything in Phase 3 can be done from a browser.

**Build:** the static dashboard in design section 11: project picker, flag list with
environment selector and kill switch, flag detail with targets, rules
editor, rollout sliders and fallthrough, JSON tab with server-side
validation errors, "try a context", history with differences and undo, 409
handling that keeps and merges edits, actor name, a guard for prod, the SDK
lines to copy, browser safety headers.

**Tests:** API contract tests for anything the dashboard relies on; the
logic without the page with Node's test runner (`make test-ui`); a manual
test script in docs/setup.md (written checklist) covering each
screen. Browser automation is an extra.

**Done when:** the demo flag's whole lifecycle (create a rule, roll it to
20%, kill it, read the history) is done only through the dashboard while
`/calculate` follows along.

**Interview angle:** why a static dashboard with no build step; how 409s
surface to a human.

---

## Phase 5: Real-time streaming and multiple replicas

**Goal:** flag changes reach every SDK in about a second, across replicas,
with no missed updates.

**Build**
- Redis pub/sub doorbell after commit; each replica subscribes and
  catches up from `change_events` (keep the 5 s safety poll).
- SSE endpoint (design section 8): `put`/`patch`/`delete`, `id: <seq>`,
  `Last-Event-ID` replay or full `put`, 15 s pings, 30 min ± jitter
  maximum age, connection limit with `503`.
- SDK streaming: parse SSE, apply by `seq`, reconnect with backoff and
  jitter, poll while disconnected, `READY` ↔ `STALE`.
- Run 2 server replicas locally (compose) behind a simple proxy or on
  two ports.

**Tests:** a change on replica A reaches a client on replica B; a client
reconnecting with an old `Last-Event-ID` gets exactly the missing patches;
one older than retention gets a `put`; duplicate events are ignored; with
Redis stopped, changes still arrive within 5 s; killing a replica moves
its clients to the other with nothing missed.

**Done when:** an app changes within about a second of a dashboard
click, through a replica restart.

**Measure:** propagation p50/p99 (commit → SDK applied) with 1 and 100
clients; memory per SSE connection.

**Interview angle:** Redis pub/sub is at-most-once, so it's a doorbell and
Postgres is the log; resumable streams with sequence numbers; why the
jittered maximum age.

---

## Phase 5A: Access (login, roles, SDK keys, published SDK)

**Goal:** a project owner outside the team can be given the dashboard,
create flags in their own project and use them in their own code. Nobody
outside gets access before this phase is done.

**Build** (needs its own design section and approval first)
- Login for the dashboard and admin API; the audit log's actor becomes the
  signed-in user instead of `X-Actor`.
- Roles per project (viewer, editor, owner); replace every `// AUTH:`
  marker.
- SDK keys: one per project and environment, stored hashed, revocable; the
  SDK is configured with a key instead of a project and environment.
- The SDK published so another project can add it to its build, with a
  short integration guide.

**Tests:** a user can't read or change another project's flags; a viewer
can't write; a revoked or wrong-environment SDK key is refused.

**Done when:** a new owner signs in, creates a flag in their project, and a
separate app outside this repository follows it using only the published
SDK and a key.

**Interview angle:** authentication vs authorization; tenant isolation;
why SDK keys are scoped and stored hashed.

---

## Phase 6: Progressive rollouts with a guardrail

**Goal:** "ramp this flag to 100% over an hour, and undo it automatically
if errors rise."

**Build:** metrics and a fault switch in the outside calculator (design
section 12); rollout plans (design section 13): table and Flyway migration,
API to create/pause/resume/abort, scheduler with `FOR UPDATE SKIP LOCKED`,
each step as an ordinary audited write, the Prometheus guardrail, plan
state and history in the dashboard; manual edits pause the plan.

**Tests:** a step runs exactly once with 2 replicas racing; pause and
resume; guardrail breach rolls back and records the reason; Prometheus
unreachable means the plan pauses (fail closed), not proceeds.

**Done when:** with `DEMO_MULTIPLY_ERROR_RATE=0.2`, a plan started at 1%
is rolled back automatically, and with 0 it reaches 100%.

**Measure:** time from the error rate rising to the rollback.

**Interview angle:** how this relates to canary deployments (CanaryGuard
rolls out code; FlagPole rolls out features); `SKIP LOCKED` vs Redis
locks.

---

## Phase 7: Observability

**Goal:** you can see what FlagPole and its flags are doing, and get told
when something is wrong.

**Build:** server metrics from design section 14 with labels pre-created
at 0; SDK evaluation counts (per flag and
variation, never who: design section 10) and the events endpoint; structured log fields
checked; stale-flag detection in the dashboard; Grafana dashboard JSON
(changes, propagation lag, connections, evaluations by variation, rollout
plans); alert rules with runbook links; docs/runbook.md.

**Done when:** a rollout and a rollback are visible on the Grafana
dashboard, and the guardrail alert fires.

**Interview angle:** label cardinality (why `userId` is never a label);
the counter-first-sample lesson from CanaryGuard.

---

## Phase 8: Kubernetes, load tests and experiments

**Goal:** measured numbers from a realistic deployment.

**Build:** kind cluster config; manifests for the server (2 replicas,
PodDisruptionBudget, probes, preStop), an app that uses the SDK (to be decided then), Postgres and Redis;
kube-prometheus-stack; k6 scripts: thousands of SSE clients plus steady
dashboard writes, and traffic to that app; experiment scripts writing CSV
rows; a failover script that kills a replica mid-stream.

**Done when:** `make kind-up deploy experiment failover` works from a
fresh machine and docs/results.md has the medians.

**Measure:** propagation p50/p99 at 1,000 and 5,000 SSE clients;
connections per replica and memory; failover: time until all clients are
back and how many updates were missed (expected 0).

---

## Phase 9: CI end to end and the full README

**Build:** CI with lint, unit, integration (Testcontainers) and a kind
end-to-end job (diagnostics on failure); the full README with
architecture, screenshots of the dashboard and Grafana, and the measured
results.

**Done when:** CI is green on a clean push and the README alone lets a
stranger run the demo.

---

## Extras (after Phase 9, in any order)
- JS SDK, proven against `testdata/bucketing-vectors.json`.
- OpenFeature provider for the Java SDK.
- Segments (reusable user lists and rule sets).
- Polygon geofences (`withinPolygon`, ray casting), e.g. delivery zones.
- SDK disk cache of the last snapshot.
- Number and JSON flag types.
- Change approvals for `prod` (four-eyes).
- Organizations above projects; deleting a project.
