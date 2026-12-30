# flagpole

FlagPole is a feature flag service written in Java. Teams define flags with
targeting rules (user id, app version, platform, location, percentage
rollouts), change them from a dashboard, and applications evaluate them
locally through an SDK that receives changes in real time. The SDK is
tried out from a small calculator app that lives outside this repository
and imports it as a library.

Full design: docs/design.md. Phase plan: docs/plan.md. Follow them; ask
before deviating, and update the design doc in the same change when a
decision changes.

## Stack
Java 25 (LTS); the libraries apps import (core, json, sdk-java) target 21. Gradle with the Kotlin DSL, the wrapper and a version
catalog (gradle/libs.versions.toml). Spring Boot, latest stable 4.x at
scaffold time (server only; check the current version, don't
guess). PostgreSQL with Flyway migrations and Spring's JdbcClient (no JPA).
Redis (Spring Data Redis, Lettuce) for pub/sub. Jackson 3 (tools.jackson) for JSON.
Micrometer with the Prometheus registry. JUnit 6 (Jupiter), AssertJ, Testcontainers,
JMH. Local dependencies: Docker Compose. Later: kind,
kube-prometheus-stack, k6.
Base package: io.github.yashhkataria.flagpole

## Repo layout
- flagpole-core/: flag model (records), Evaluator, Bucketer, operators,
  Validator. Zero runtime dependencies; shared by server and SDK.
- flagpole-json/: the flag model's JSON mapping, shared by server and SDK.
  Depends on flagpole-core and Jackson only.
- flagpole-server/: Spring Boot service. Packages: admin (admin API),
  sdkapi (snapshot endpoint), stream (SSE), store (Postgres), audit, seed,
  web (request ids, errors), rollout (scheduled rollouts, Phase 6), metrics. The dashboard is static
  files under src/main/resources/static/.
- flagpole-sdk-java/: client library. Depends on flagpole-core,
  flagpole-json and Jackson only; uses the JDK's java.net.http.HttpClient.
- flags/: seed flag files (JSON), provisioned at server startup.
- testdata/bucketing-vectors.json: hash test vectors every SDK must pass.
- deploy/: compose.yaml, kind/, k8s/, monitoring/.
- loadtest/: k6 scripts. scripts/: experiment runners and tool checks.
- docs/: design.md, plan.md, notes.md, setup.md, results.md, img/.

## Conventions
- Propose a plan before writing code; keep each change small.
- Records for immutable data; sealed interfaces when a value is one of a
  fixed set of shapes; switch pattern matching over them. No Lombok.
- Constructor injection only. No field injection, no static state.
- flagpole-core is pure: no I/O, no logging framework, no clock reads
  (take a java.time.Clock when time matters).
- Timeouts on every network call (HTTP client, JDBC, Redis). No unbounded
  waits, no unbounded queues.
- Virtual threads on in Spring (spring.threads.virtual.enabled=true).
- Errors from HTTP APIs are RFC 9457 problem details (Spring ProblemDetail).
- Structured JSON logs (Spring Boot structured logging). Every request
  line carries request_id; every flag-related line carries flag_key and env.
- Attribute names and values belong to the app: no built-in names except
  `userId`, and never trim, re-case or correct them.
- Redis only says that something changed; what changed is read from Postgres.
  Everything must work without Redis, only slower.
- The SDK never sends, logs or stores user ids or attributes.
- An `ETag` must change whenever anything in the body can; admin API
  responses are `no-store`.
- The dashboard inserts text only as text, never as HTML.
- Tests: JUnit (Jupiter) parameterized tests (table-driven) for pure logic;
  Testcontainers for Postgres and Redis; MockMvc for API slices.
- No new dependencies without asking.
- Config via environment variables, documented in the README.
- After each change, explain what you did and why in a few lines.
- Never create cloud resources without asking first.
- Out of scope until Phase 5A: authentication and authorization. The
  admin API and dashboard are unauthenticated; expose them only on
  localhost or inside the cluster. Mark the places auth will plug in with
  a `// AUTH:` comment.

## Phase gate (mandatory)
A phase is done only when all of these hold, in this order:
1. Tests pass (`make test`) and the phase is verified end to end
   (locally with Docker Compose until Phase 8, in kind from Phase 8 on).
2. docs/design.md, README and the Status section below are updated.
3. docs/notes.md has the phase's entry with every template field filled:
   what was built, key decision, trade-off, what broke and the fix, an
   interview question, and measured numbers.
4. The phase is committed, pushed, and tagged `phase-N`.
Do not propose or start the next phase while the previous phase's
notes.md entry is missing or incomplete; write it first.

## Commands
Planned targets (add each one in the phase that needs it):
make help | make tools | make up | make down | make test | make test-unit
make test-ui | make bench | make server | make replicas | make publish-local | make lint | make build
make kind-up | make kind-down | make deploy | make load | make experiment
make failover | make e2e

## Status
Phase 0 (project setup) done. Phase 1 (evaluation engine) done. Phase 2
(server, storage and admin API) done: projects, Postgres with Flyway, the
locked write path with each version stored once plus change events and
audit, admin API, seed files,
export and import, in-memory snapshots with the SDK snapshot endpoint
(`make server`, `make demo-api`, `make measure`).
Phase 3 (Java SDK) done: polling SDK that never breaks its app, tolerant
reading, refresh right after a save, `make publish-local`, tried from a
calculator outside this repository (~/Desktop/flagpole-calculator, no git).
Phase 4 (dashboard) done: static pages under
flagpole-server/src/main/resources/static/ (no framework, no packages) that
use only the admin API; logic without the page in js/model.js and js/diff.js,
tested by `make test-ui`; hand checklist in docs/setup.md.
Phase 5 (real-time streaming) done: SSE stream per environment that resumes
from `<database id>-<seq>`, Redis doorbell between replicas, SDK streaming
with polling as the fallback, `make replicas`.
Next: Phase 5A (access), not started. Phase 5A
(login, roles, SDK keys) must be done before anyone outside gets access.
