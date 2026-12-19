# FlagPole design

## 1. What it is

FlagPole lets a team change how running software behaves without
redeploying it. A **flag** has two or more **variations** (for a boolean
flag: `off` and `on`). For each **environment** (`dev`, `prod`), the flag
has a configuration: is it enabled, which users are targeted directly,
which **rules** apply in what order, and what everyone else gets.

Applications use an **SDK** that downloads all flag configurations once,
evaluates flags **locally in memory** (no network call per check) and
receives changes over a stream within about a second.

### Goals
- Targeting by user id, app version, platform, country and city, location
  (radius), and percentage rollouts that are sticky per user.
- A static web dashboard to view and change flags, test a context and see
  the audit history.
- Flag changes reach every connected SDK quickly, with no missed updates,
  across several server replicas.
- An SDK that never breaks its host app: if FlagPole is down, it serves
  the last known flags, or the caller's defaults.
- A kill switch, scheduled progressive rollouts with a metric guardrail,
  full audit history, metrics, dashboards and alerts.

### Non-goals (for now)
- Authentication, authorization, users and roles (see `// AUTH:` markers).
- Multiple projects or organizations (one implicit project).
- Experimentation statistics (A/B significance).
- SDKs other than Java (a JS SDK is an extra; section 6 makes it possible).

## 2. Architecture

```mermaid
flowchart LR
  dash["Dashboard<br/>(static HTML/JS)"] -->|admin API| srv
  seed["flags/*.json<br/>seed files"] -->|startup| srv
  subgraph srv["flagpole-server (2+ replicas)"]
    admin["admin API"]
    sdkapi["snapshot API"]
    stream["SSE stream"]
  end
  srv -->|flags, audit, change log| pg[("PostgreSQL")]
  srv <-->|change doorbell| redis[("Redis pub/sub")]
  sdk["Java SDK inside<br/>demo-calculator"] -->|GET snapshot| sdkapi
  stream -->|put / patch / delete| sdk
  sdk -->|evaluation counts| srv
  prom["Prometheus"] -->|scrape| srv
  prom -->|scrape| demo["demo-calculator"]
  srv -->|guardrail queries| prom
```

PostgreSQL is the source of truth. Redis only tells replicas that
something changed ("a doorbell"); a replica that misses a Redis message
still catches up from Postgres (section 8).

## 3. Data model

### Flag (shared across environments)
| Field | Meaning |
|---|---|
| `key` | Unique id, `^[a-z0-9][a-z0-9-]{1,63}$`, e.g. `calc-multiply` |
| `description` | Free text |
| `type` | `boolean` or `string` (`number` and `json` are extras) |
| `variations` | Ordered list of `{key, value}`; boolean flags have exactly `off=false`, `on=true` |
| `salt` | Random string generated at creation; used in bucketing (section 6) |
| `archived` | Archived flags are invisible to SDKs |
| `version` | Incremented on every change; used for optimistic concurrency |

### Environment configuration (one per flag per environment)
| Field | Meaning |
|---|---|
| `enabled` | The kill switch. `false` → everyone gets `offVariation` |
| `offVariation` | Variation served when disabled |
| `targets` | `{variationKey: [userId, ...]}`: individual users, checked before rules |
| `rules` | Ordered list; the first rule whose conditions all match decides |
| `fallthrough` | What everyone else gets: a variation or a rollout |
| `version` | Incremented on every change to this configuration |

A **rule** is `{id, description, conditions[], serve}`. Conditions are
ANDed. `serve` is either `{variation}` or `{rollout: [{variation,
weight}], bucketBy}` where weights are in thousandths of a percent and
sum to 100000. `bucketBy` defaults to `userId` and must name a string
attribute: numbers turn into text differently in each language, which
would give the same user different buckets in different SDKs.

A **condition** is `{attribute, operator, values[], negate?}`.

### Example: the demo flag (`flags/calc-multiply.json`)
```json
{
  "key": "calc-multiply",
  "description": "Calculator multiplies instead of adding",
  "type": "boolean",
  "variations": [{"key": "off", "value": false}, {"key": "on", "value": true}],
  "environments": {
    "dev": {
      "enabled": true,
      "offVariation": "off",
      "targets": {"on": ["yash"]},
      "rules": [
        {
          "id": "android-beta",
          "description": "20% of Android users on app 5.0.0 or newer",
          "conditions": [
            {"attribute": "platform", "operator": "in", "values": ["android"]},
            {"attribute": "appVersion", "operator": "semverGte", "values": ["5.0.0"]}
          ],
          "serve": {"rollout": [{"variation": "on", "weight": 20000},
                                {"variation": "off", "weight": 80000}]}
        },
        {
          "id": "gurugram-pilot",
          "description": "Everyone within 10 km of Gurugram",
          "conditions": [
            {"attribute": "location", "operator": "withinRadiusKm",
             "values": ["28.4595", "77.0266", "10"]}
          ],
          "serve": {"variation": "on"}
        }
      ],
      "fallthrough": {"variation": "off"}
    }
  }
}
```

## 4. Evaluation

Input: a flag, an environment configuration, a **context** and the
caller's default value. Output: an `EvaluationResult {value, variationKey,
reason, flagVersion, configVersion}`, where `reason` is one of `OFF`,
`TARGET_MATCH`, `RULE_MATCH {ruleId, ruleIndex}`, `FALLTHROUGH`,
`FLAG_NOT_FOUND` or `ERROR {kind}`. Both versions are returned, so it is
clear which change (to the flag, or to this environment) produced a
result. Evaluation never throws.

**Prepare once, evaluate many times.** A flag and one environment's
configuration are first turned into a `PreparedFlag`: target lists become
a hash map, `in` values a hash set, numbers and semvers are parsed, and
every result that doesn't depend on the user (rule matches, fallthrough,
off) is built ahead of time. This happens once per change; evaluation then
only reads it. `prepare` runs the Validator, and a flag that fails
validation evaluates to the caller's default with `ERROR MALFORMED_FLAG`
(it can't normally get there: writes are validated first).
`evaluate(flag, config, context, default)` is a shortcut that prepares and
evaluates in one call, for tests and the dashboard's "try it".

Order:
1. Flag missing or archived → caller's default, reason `FLAG_NOT_FOUND`.
2. Flag fails validation → caller's default, reason `ERROR` with kind
   `MALFORMED_FLAG`.
3. `enabled == false` → `offVariation`, reason `OFF`.
4. `userId` in a target list → that variation, reason `TARGET_MATCH`.
5. Rules in order; the first whose conditions all match → its `serve`,
   reason `RULE_MATCH` (with `ruleId`, `ruleIndex`).
6. Otherwise → `fallthrough`, reason `FALLTHROUGH`.
7. If `serve` is a rollout and the `bucketBy` attribute is missing or not a
   string → caller's default, reason `ERROR` with kind `MISSING_BUCKET_KEY`.
8. If the variation's value doesn't match the type of the caller's default
   (e.g. `boolVariation` on a string flag) → caller's default, reason
   `ERROR` with kind `WRONG_TYPE`.

A condition on an attribute the context doesn't have, or whose value has
the wrong type for the operator (e.g. `startsWith` on a number), evaluates
to **false** (not an error), and `negate` doesn't turn either into a
match. A rule with no conditions matches everyone.

## 5. Context and operators

A context is `{userId, attributes}`. Built-in attributes (the demo sends
all of them):

| Attribute | Type | Example |
|---|---|---|
| `userId` | string | `"user-42"` |
| `appVersion` | semver string | `"5.12.0"` |
| `platform` | string | `"android"`, `"ios"`, `"web"` |
| `country` | ISO 3166-1 alpha-2 | `"IN"` |
| `city` | string | `"Gurugram"` |
| `location` | `{lat, lon}` | `{"lat": 28.45, "lon": 77.02}` |

Any other key in `attributes` is a custom attribute (string, number or
boolean).

| Operator | Applies to | Meaning |
|---|---|---|
| `in` | string, number, boolean | value equals any of `values` (checked with a HashSet); numbers compare as numbers (`1` matches `"1.0"`), booleans match `"true"`/`"false"` |
| `startsWith`, `endsWith`, `contains` | string | any of `values` |
| `lt`, `lte`, `gt`, `gte` | number | compared with `values[0]` |
| `semverEq`, `semverLt`, `semverLte`, `semverGt`, `semverGte` | semver | SemVer 2.0 precedence, pre-releases included |
| `withinRadiusKm` | location | `values = [lat, lon, km]`, haversine distance |

Condition `values` are always strings in the JSON (`["10"]`, not `[10]`);
numeric, semver and location operators parse them when the flag is
prepared, and the Validator rejects values that don't parse. Operators
are stored as strings too, so an unknown one reaches the Validator and is
reported with its path instead of failing JSON parsing.

String comparison is case-sensitive; `country` values are upper-cased on
input (in the context and in condition values). SemVer is strict: no
leading `v`, build metadata ignored for comparison. `withinRadiusKm`
includes the boundary (distance ≤ km) and uses a mean Earth radius of
6371.0 km. A regex operator is deliberately left out: user-supplied regexes
can be made catastrophically slow (ReDoS) inside every client app.
Polygon geofences (`withinPolygon`) and reusable **segments** are extras.

Validation limits (rejected with a 400 problem detail): at most 100 rules,
20 conditions per rule, 10,000 values per condition, 1,000 target users
per variation, 256 KB per flag document. The Validator in flagpole-core
checks all of these except the document size, which the server checks on
the raw JSON (core never sees bytes). It also rejects: unknown operators
and flag types, values that don't parse for their operator, references to
variations that don't exist, rollout weights that don't sum to 100000, a
user listed under two variations' targets, rule ids that are missing,
repeated or don't match the flag key pattern, and a `bucketBy` (or a
`withinRadiusKm`) on a built-in attribute of the wrong type.

## 6. Bucketing (percentage rollouts)

```
input  = flagKey + ":" + salt + ":" + bucketByValue      (UTF-8)
hash   = MurmurHash3_x86_32(input, seed 0) as unsigned 32-bit
bucket = hash % 100000                                    (0..99999)
```

Walk the rollout list in stored order, adding weights; the first variation
whose cumulative weight exceeds `bucket` is served.

Properties (each has a test):
- **Sticky:** the same user always gets the same bucket for a flag.
- **Independent across flags:** the key and salt are in the input, so
  being in the first 10% of one flag says nothing about another.
- **Monotonic ramps:** if the list order is unchanged and only weights
  move, raising `on` from 10% to 20% keeps everyone who already had `on`.
  The dashboard always keeps the rollout list in variation order.
- **Accurate:** over 100,000 random user ids, every variation's share is
  within ±0.5 percentage points of its weight.
- **Portable:** MurmurHash3 is implemented in flagpole-core (no library).
  `testdata/bucketing-vectors.json` holds inputs and expected buckets;
  every SDK in any language must pass it.

## 7. Storage (PostgreSQL)

```
environments  (id text PK, name, sequence bigint NOT NULL DEFAULT 0, created_at)
flags         (key text PK, description, type, variations jsonb, salt,
               archived bool, version int, created_at, updated_at)
flag_configs  (flag_key FK, env_id FK, config jsonb, version int,
               updated_at, PK (flag_key, env_id))
change_events (env_id, seq bigint, flag_key, kind text /* upsert|delete */,
               payload jsonb, created_at, PK (env_id, seq))
audit_log     (id bigserial PK, at, actor, request_id, flag_key, env_id,
               action, before jsonb, after jsonb)
```

Rules, targets and fallthrough are stored as one `config jsonb` document
and validated in Java (flagpole-core's Validator) before writing. Decision:
the configuration is always read and written as a whole, and the same
JSON is what SDKs receive; normalized tables would add joins for no gain.
Trade-off: Postgres can't enforce rule structure; the validator must.

### Write path (one transaction)
1. `SELECT sequence FROM environments WHERE id = ? FOR UPDATE` (lock the
   environment row; flag-level changes lock every environment in id order
   to avoid deadlocks).
2. `UPDATE flag_configs ... WHERE flag_key = ? AND env_id = ? AND version
   = ?` → 0 rows means someone else changed it: **409 Conflict**.
3. `sequence + 1` → insert into `change_events` with that `seq`.
4. Insert into `audit_log` (before and after documents).
5. Commit; **after commit**, publish `{env, seq}` to Redis channel
   `flagpole:changes:<env>`.

Why a per-environment sequence under a row lock instead of a `bigserial`:
sequence values are handed out before commit, so with `bigserial` a write
that got id 11 can commit before the one that got 10. A client that has
seen 11 would then skip 10 forever. Locking the environment row makes
commit order equal sequence order.

`change_events` older than 7 days (configurable) are deleted by a
scheduled job; a client whose last seen `seq` is older gets a full
snapshot instead.

## 8. Change propagation

Each server replica keeps an in-memory **snapshot** per environment: every
non-archived flag with its configuration, plus the last applied `seq`.

- On a Redis message, and also every 5 s as a safety net (Redis pub/sub
  drops messages while a subscriber is disconnected), a replica reads
  `change_events WHERE env_id = ? AND seq > lastSeq ORDER BY seq`, applies
  them to its snapshot and pushes each one to its connected SSE clients.
- The snapshot API serves the in-memory snapshot with `ETag: "<seq>"`, and
  answers `304 Not Modified` to a matching `If-None-Match`.

### SSE stream
`GET /sdk/v1/environments/{env}/stream`, `text/event-stream`, events with
`id: <seq>`:

| Event | Data |
|---|---|
| `put` | full snapshot `{seq, flags[]}`, sent on connect |
| `patch` | `{seq, flag}` (one flag with this environment's config) |
| `delete` | `{seq, key}` (flag archived) |

- On reconnect the client sends `Last-Event-ID`. If that `seq` is still in
  `change_events`, the server replays the missing patches; otherwise it
  sends a `put`.
- A comment line (`: ping`) every 15 s keeps proxies from closing idle
  connections and lets clients detect dead streams.
- The server closes each stream after 30 min ± random jitter, so
  long-lived connections rebalance across replicas after a scale-up.
- Per-replica connection limit (default 5,000); beyond it, `503` with
  `Retry-After`.

Clients apply an update only if its `seq` is greater than the last one
they applied, so duplicates and replays are harmless.

## 9. APIs

All JSON, errors as RFC 9457 problem details.

### Admin API (`/api/v1`, used by the dashboard)
| Method and path | Purpose |
|---|---|
| `GET /environments` | list environments |
| `GET /flags?env=` | list flags with that environment's on/off state |
| `POST /flags` | create a flag (configs created disabled in every environment) |
| `GET /flags/{key}` | flag with all environment configs and versions |
| `PATCH /flags/{key}` | description, variations; `If-Match: <version>` |
| `PUT /flags/{key}/environments/{env}` | replace one environment's config; `If-Match` |
| `POST /flags/{key}/environments/{env}/toggle` | `{enabled}`: the kill switch; no `If-Match` needed |
| `DELETE /flags/{key}` | archive (soft delete) |
| `GET /flags/{key}/audit` | audit history, newest first |
| `POST /evaluate` | `{flagKey, env, context}` → result and reason (the dashboard's "try it") |
| `GET /export`, `POST /import` | all flags in the seed-file format |

`If-Match` mismatches return `409` with the current version. The actor in
the audit log is taken from the `X-Actor` header (default `anonymous`)
until authentication exists.

### SDK API (`/sdk/v1`)
| Method and path | Purpose |
|---|---|
| `GET /environments/{env}/flags` | full snapshot, `ETag` / `304` |
| `GET /environments/{env}/stream` | SSE (section 8) |
| `POST /environments/{env}/events` | batched evaluation counts (Phase 7) |

## 10. Java SDK

```java
FlagPoleClient client = FlagPoleClient.builder()
    .baseUrl("http://localhost:8080").environment("dev")
    .initTimeout(Duration.ofSeconds(5)).build();

EvalContext ctx = EvalContext.builder("user-42")
    .appVersion("5.12.0").platform("android").location(28.45, 77.02).build();

boolean multiply = client.boolVariation("calc-multiply", ctx, false);
EvaluationDetail<Boolean> detail = client.boolVariationDetail("calc-multiply", ctx, false);
client.onFlagChange("calc-multiply", change -> log.info("changed: {}", change));
```

- **States:** `INITIALIZING` → `READY` (has data, stream up) ↔ `STALE`
  (has data, stream down) ; `FAILED` (never got data). In every state the
  variation methods return a value: flag data if any, else the default.
- **Startup:** fetch the snapshot, wait up to `initTimeout`; on timeout,
  start in `INITIALIZING`/`FAILED` and keep trying in the background.
- **Streaming:** on by default. Reconnect with exponential backoff and
  full jitter (1 s → 30 s cap). While the stream is down, poll the
  snapshot every 30 s (with `If-None-Match`).
- **Polling mode:** streaming off, poll every `pollInterval` (default 60 s).
- **Threading:** variation methods are lock-free reads of an immutable
  snapshot swapped atomically (`AtomicReference`); updates build a new
  snapshot.
- **Never throws** from variation methods, never blocks them on the network.
- **Dependencies:** flagpole-core and Jackson 3 (`tools.jackson`, the major
  version Spring Boot 4 uses, so an app using both carries one Jackson) only.
  The build fails if anything else reaches the runtime classpath. Shading
  Jackson is an extra.
- `close()` stops the stream, the poller and the event flusher.

## 11. Dashboard and seed files

The dashboard is static HTML, CSS and plain JavaScript under
`flagpole-server/src/main/resources/static/`, served by the server. No
framework, no build step, no CDN, so it also works inside kind.

Pages:
- **Flags:** environment selector; each flag with an on/off switch (the
  kill switch, with a confirmation) and a summary of its rules.
- **Flag detail:** variations; individual targets; a rules editor (add,
  remove, reorder rules; condition rows with attribute, operator and value
  inputs); rollout sliders that keep weights summing to 100%; fallthrough.
- **JSON tab:** the raw environment configuration, editable, with the
  server's validation errors shown next to it.
- **Try a context:** fill in user id, app version, platform, location; see
  the value, variation and reason from `POST /evaluate`.
- **History:** the audit log with before/after differences.
- **Conflicts:** a `409` shows "This flag changed since you opened it",
  with a reload button. Nothing is overwritten silently.
- **Actor:** a name field stored in the browser's localStorage and sent as
  `X-Actor`.

**Seed files**, the same idea as provisioning Grafana dashboards from the
repo: on startup the server reads `flags/*.json` (the format in section 3)
and creates any flag that doesn't exist yet. Unlike Grafana, the dashboard
must be able to change flags, so seeds never overwrite an existing flag;
`GET /export` writes the current state back in the same format, so flags
can be reviewed and committed like code.

## 12. Demo app: demo-calculator

```java
int calculate(int a, int b, EvalContext ctx) {
    return client.boolVariation("calc-multiply", ctx, false) ? a * b : a + b;
}
```

`GET /calculate?a=3&b=4` with headers `X-User-Id`, `X-App-Version`,
`X-Platform`, `X-Country`, `X-City`, `X-Lat`, `X-Lon`:

```json
{"a": 3, "b": 4, "result": 12, "operation": "multiply",
 "flag": {"key": "calc-multiply", "variation": "on", "reason": "RULE_MATCH", "ruleId": "gurugram-pilot"}}
```

It exposes `demo_requests_total{operation, status}` and a latency
histogram. A fault switch (`DEMO_MULTIPLY_ERROR_RATE`, default 0) makes the
multiply path fail that fraction of requests, so Phase 6 can show a
guardrail rolling a bad flag change back.

## 13. Progressive rollouts and guardrails (Phase 6)

A **rollout plan** on one flag environment: steps (e.g. 1%, 5%, 25%, 50%,
100% of `on` in the fallthrough), a hold time per step, and an optional
guardrail: a PromQL query and a threshold (e.g. the demo's multiply error
rate above 5%).

- A scheduler on every replica claims due plans with `SELECT ... FOR
  UPDATE SKIP LOCKED`, so each step runs exactly once across replicas
  (Postgres row locks this time, compared with CanaryGuard's Redis locks).
- Each step is an ordinary config write (audit, change event, stream).
- Guardrail breach → set `on` back to 0%, mark the plan `ROLLED_BACK`,
  record the reason; an alert fires.
- Pause, resume and abort from the dashboard. Any manual edit to that
  flag environment pauses the plan.

## 14. Observability

Server metrics:
- `flagpole_flag_changes_total{env, action}`
- `flagpole_sse_connections{env}`
- `flagpole_stream_events_sent_total{env, type}`
- `flagpole_change_apply_lag_seconds` (commit → applied on this replica)
- `flagpole_evaluations_total{env, flag, variation}` (from SDK event batches)
- `flagpole_rollout_steps_total{result}`

Every known label value is created at 0 at startup (the CanaryGuard
lesson: a counter that appears already at 1 hides its first increase).
`userId` is never a label.

SDK: counts evaluations per flag and variation in memory and posts a batch
every 10 s; drops counts (with a counter) if the server is unreachable,
never buffers without bound.

Also: a Grafana dashboard as JSON in the repo loaded by the sidecar; alert
rules (a replica not scraped, a guardrail rollback, SSE connections
dropping sharply); **stale flags** in the dashboard: flags not evaluated
for 7 days, or serving one variation to 100% for 30 days ("remove from
code").

## 15. Failure modes

| Failure | Behaviour |
|---|---|
| FlagPole server down | SDKs keep serving their last snapshot (`STALE`); new apps serve defaults until it's back |
| Redis down | Replicas still catch up from Postgres every 5 s; propagation slows from ~1 s to ≤ 5 s |
| Postgres down | Admin writes fail (503); SDKs and streams keep serving the in-memory snapshot |
| A replica dies | Its SSE clients reconnect to another replica and resume with `Last-Event-ID` |
| Lost Redis message | The 5 s catch-up applies it |
| Two dashboard users edit at once | The second save gets 409; nothing is lost |
| Bad flag change | Kill switch or audit history (revert); in a rollout plan, the guardrail |

## 16. Open questions
- Number and JSON flag types: when the demo needs them.
- Disk cache for the SDK's last snapshot (start with data even if the
  server is down at boot): extra.
- An OpenFeature provider for the Java SDK: extra (OpenFeature is the CNCF
  standard API for feature flags).
