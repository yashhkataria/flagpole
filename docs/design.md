# FlagPole design

## 1. What it is

FlagPole lets a team change how running software behaves without
redeploying it. A **flag** has two or more **variations** (for a boolean
flag: `off` and `on`). For each **environment** (`dev`, `prod`), the flag
has a configuration: is it enabled, which users are targeted directly,
which **rules** apply in what order, and what everyone else gets.

Flags belong to a **project**: one application or team, with its own flags
and environments. A project owner creates flags in the dashboard and uses
the flag keys in their own code through the SDK; no JSON file is needed
(seed files, section 11, are optional starter data).

Applications use an **SDK** that downloads all flag configurations once,
evaluates flags **locally in memory** (no network call per check) and
receives changes over a stream within about a second.

### Goals
- Targeting by user id and by any attribute the app chooses to pass (city,
  plan, app version, location, ...), and percentage rollouts that are sticky
  per user.
- Who an app's users are never leaves the app.
- A static web dashboard to view and change flags, test a context and see
  the audit history.
- Flag changes reach every connected SDK quickly, with no missed updates,
  across several server replicas.
- An SDK that never breaks its host app: if FlagPole is down, it serves
  the last known flags, or the caller's defaults.
- A kill switch, scheduled progressive rollouts with a metric guardrail,
  full audit history, metrics, dashboards and alerts.

### Non-goals (for now)
- Authentication, authorization, users and roles until Phase 5A (see
  `// AUTH:` markers). Projects separate flags; they don't protect them.
  Until Phase 5A nobody outside gets access: the server stays on localhost
  or inside the cluster.
- Organizations above projects.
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
  sdk["Java SDK inside<br/>an app"] -->|GET snapshot| sdkapi
  stream -->|put / patch / delete| sdk
  sdk -->|evaluation counts| srv
  prom["Prometheus"] -->|scrape| srv
  prom -->|scrape| app["the app"]
  srv -->|guardrail queries| prom
```

PostgreSQL is the source of truth. Redis only tells replicas that
something changed ("a doorbell"); a replica that misses a Redis message
still catches up from Postgres (section 8).

## 3. Data model

### Project
`{key, name}`. The key follows the flag key pattern. Every project starts
with the environments `dev` and `prod`. A project called `default` always
exists; seed files go into it. Flag keys are unique within a project, so
two projects can both have a `new-checkout`. Projects can't be deleted yet.

### Flag (shared across environments)
| Field | Meaning |
|---|---|
| `key` | Unique id within the project, `^[a-z0-9][a-z0-9-]{1,63}$`, e.g. `calc-multiply` |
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

### Flag document (seed files, export and import)
One JSON object with the flag's fields and an `environments` map. `salt` is
optional: leave it out and one is generated. Export always writes it,
because a flag imported with a new salt would put every user in a new
bucket and reshuffle its rollouts. An environment that isn't listed is
created disabled, serving `off` (for a string flag, its first variation).
Versions are not part of the document. An export (and an import body) is
`{"flags": [document, ...]}`; a seed file holds one document. Unknown fields are rejected, so a
typo like `"enabld"` is an error instead of being ignored. SDKs read
more tolerantly (section 10).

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

A context is `{userId, attributes}`. **The attributes' names belong to the
app.** FlagPole offers no list and gives no name a meaning: an app passes
`city`, `plan` or `storeId`, and its rules use the same names. A fixed list
would mean that whoever needs one more attribute has to ask us first.

Only the *kind* of a value is known, because comparing needs it:

| Kind | Example |
|---|---|
| text (also versions) | `"Delhi"`, `"5.12.0"` |
| number | `42` |
| true/false | `true` |
| location | `{"lat": 28.45, "lon": 77.02}` |

`userId` is the only name FlagPole knows: named users and, by default,
percentage splits need it. It is optional, and always text.

The cost, accepted: a misspelled name or value is not an error. The
condition is false, and the user falls through to the next rule. The
dashboard helps by suggesting the names a flag already uses, and "try it"
shows the reason. The Validator can't warn either that a number comparison
is used on what an app sends as text.

In the SDK's context builder a value that is null or makes no sense (a
latitude of 200, a NaN) is left out instead of throwing, so it behaves like
any missing attribute: a device with a broken GPS must not crash the app.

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

Names and values belong to the app and are never changed, corrected or
judged: not trimmed, not lower-cased, not checked for typos, in the
dashboard, the server or the SDK. They are compared exactly, so `IN` and
`in`, or `Delhi` and `Delhi` with a space after it, are different. SemVer is strict: no
leading `v`, build metadata ignored for comparison. `withinRadiusKm`
includes the boundary (distance ≤ km) and uses a mean Earth radius of
6371.0 km. A regex operator is deliberately left out: user-supplied regexes
can be made catastrophically slow (ReDoS) inside every client app.
Polygon geofences (`withinPolygon`) and reusable **segments** are extras.

Validation limits (rejected with a 400 problem detail): at most 100 rules,
20 conditions per rule, 10,000 values per condition, 1,000 target users
per variation, 256 KB per environment configuration. The Validator in flagpole-core
checks all of these except the size, which the server checks on the JSON
(core never sees bytes). Request bodies are read up to 256 KB (16 MB for
an import) and refused beyond that. It also rejects: unknown operators
and flag types, values that don't parse for their operator, references to
variations that don't exist, rollout weights that don't sum to 100000, a
user listed under two variations' targets, rule ids that are missing,
repeated or don't match the flag key pattern, and a number or location
comparison on `userId`.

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
projects             (project_key PK, name, created_at)
environments         (project_key FK, env_id, name, sequence bigint DEFAULT 0,
                      created_at, PK (project_key, env_id))
flags                (project_key FK, flag_key, type, salt, version → current,
                      PK (project_key, flag_key))
flag_versions        (project_key, flag_key, version, description, variations
                      jsonb, archived, created_at,
                      PK (project_key, flag_key, version))
flag_configs         (project_key, flag_key, env_id, version → current,
                      PK (project_key, flag_key, env_id))
flag_config_versions (project_key, flag_key, env_id, version, config jsonb,
                      created_at, PK (project_key, flag_key, env_id, version))
change_events        (project_key, env_id, seq bigint, flag_key,
                      kind /* upsert|delete */, flag_version, config_version,
                      created_at, PK (project_key, env_id, seq))
audit_log            (id bigserial PK, at, actor, request_id, project_key,
                      flag_key, env_id, action, from_version, to_version)
```

**Each version is stored once.** A row in `flag_versions` or
`flag_config_versions` is never changed; the current state, the change log
and the audit log refer to it by number. Before, one edit wrote the same
configuration four times (current, event, audit before, audit after), and
nothing guaranteed that the copies agreed. Storing it once halves what is
kept forever and makes undo simple: save an old version's configuration
again, as a new version. Trade-off: reading a flag's current state from
Postgres takes a join, which only the admin API pays; SDKs are served from
memory. Old versions are kept forever, because the audit log needs them.

**Why `project_key` is in every key.** An environment and a flag each
belong to exactly one project (one-to-many), so the link is a column, not a
separate relation table. `flag_configs` is the relation table between flags
and environments, which are many-to-many; having `project_key` in both of
its foreign keys lets Postgres refuse a flag of one project in an
environment of another. It also keeps each project's rows together, so the
tables can be partitioned by project later.

**Why `change_events` and `audit_log` are separate.** Every replica reads
events every few seconds, needs one gap-free sequence per environment, and
deletes them after 7 days. The audit log is read by people, kept forever,
and has one row per action however many environments it affects.

`env_id` in `audit_log` is null for a change to the flag itself, which
affects every environment; the versions are then the flag's, otherwise the
configuration's. `request_id` links the entry to the logs and isn't unique:
an import is one request with many entries.

Rules, targets and fallthrough are stored as one `config jsonb` document
and validated in Java (flagpole-core's Validator) before writing. Decision:
the configuration is always read and written as a whole, and the same
JSON is what SDKs receive; normalized tables would add joins for no gain.
Trade-off: Postgres can't enforce rule structure; the validator must.

### Write path (one transaction)
1. `SELECT sequence FROM environments WHERE project_key = ? AND env_id =
   ? FOR UPDATE` (lock the environment row; flag-level changes lock every
   environment of the project in id order to avoid deadlocks).
2. Read the flag and configuration, compare the version with `If-Match`
   → different means someone else changed it: **409 Conflict**. Then
   validate, insert the new version and make it current. The lock makes this check-then-write safe: nobody
   else can change this environment until commit.
3. `sequence + 1` → insert into `change_events` with that `seq`.
4. Insert into `audit_log` (who, and the version numbers before and after).
5. Commit; **after commit**, publish `{env, seq}` to Redis channel
   `flagpole:changes:<project>:<env>`.

Creating or importing flags uses a fixed number of statements however many
flags there are: the locks are held meanwhile, and a kill switch must not
wait for a big import.

Setting a flag to the state it is already in (a toggle to the same
`enabled`) writes nothing: no new version, change event or audit entry.
Waiting for a lock is limited to 3 s and a statement to 5 s; past that, or
when Postgres is unreachable, the API answers `503`.

Why a per-environment sequence under a row lock instead of a `bigserial`:
sequence values are handed out before commit, so with `bigserial` a write
that got id 11 can commit before the one that got 10. A client that has
seen 11 would then skip 10 forever. Locking the environment row makes
commit order equal sequence order.

`change_events` older than 7 days (configurable) are deleted by a
scheduled job; a client or replica whose last seen `seq` is older gets a
full snapshot instead (the first event after its `seq` isn't `seq + 1`).

## 8. Change propagation

Each server replica keeps an in-memory **snapshot** per environment of each
project: every non-archived flag with its configuration, plus the last
applied `seq`.

- **After a commit** the replica that saved refreshes that one environment
  from `change_events` (`seq > lastSeq`, in order) and pushes each change to
  its connected apps. The refresh runs on a thread of its own, and signals
  for an environment that is already waiting are merged: a request that
  waited for it would hold a database connection the refresh may need.
- **The other replicas** hear of it through Redis pub/sub: a message naming
  the project and environment, never the change itself. Redis forgets a
  message nobody is listening to, so it is only a doorbell; what changed is
  always read from Postgres.
- **Every 5 s** each replica compares all environments with Postgres, for
  messages that got lost. So without Redis everything works, up to 5 s
  later: a server even starts without it, and subscribes when it is there.
- **Which database:** change numbers start again in a new database, so
  `database_identity` holds a random id, created with the database. Every
  position an app is given is `<database id>-<seq>`; if the id doesn't match,
  the app gets everything. After restoring a backup, give the database a new
  id (the SQL is in `V2__database_id.sql`).
- The snapshot API serves the in-memory snapshot with
  `ETag: "<seq>-<fingerprint>"` (8 bytes of the body's SHA-256), and answers
  `304 Not Modified` to a matching `If-None-Match`. The number alone isn't
  enough: a database that was reset reuses numbers, and an app would keep its
  old flags without noticing.

### SSE stream
`GET /sdk/v1/projects/{project}/environments/{env}/stream`, `text/event-stream`, events with
`id: <database id>-<seq>`:

| Event | Data |
|---|---|
| `put` | full snapshot `{db, seq, flags[]}` |
| `patch` | one flag with this environment's config, as in the snapshot |
| `delete` | `{key}` (flag archived) |

- **On connect** the app sends the last id it has as `Last-Event-ID`. The
  server sends the changes after it; if it can't (another database, more than
  1,000 changes behind, or changes older than 7 days), a `put`. A replica
  keeps the last 1,000 changes in memory, and reads the ones from before its
  start from Postgres once, so a restart doesn't make every app download
  everything.
- **A replica that is behind the app** (it hasn't heard of a change another
  one already sent) looks at Postgres before it answers. If Postgres is down,
  it sends nothing older and waits.
- **Slow apps:** every connection has a queue of 256 messages and its own
  virtual thread that writes them. An app that stops reading blocks only its
  own thread; when its queue is full it is disconnected, reconnects and gets
  what it missed.
- A comment line (`: ping`) every 15 s keeps proxies from closing idle
  connections and lets apps detect dead ones.
- The server closes each stream after 30 min ± 20% at random, so long-lived
  connections rebalance across replicas after a scale-up.
- **On shutdown** streams are closed first. The web server waits for running
  requests, and these would never end; the apps reconnect to another replica.
- Per-replica connection limit (default 5,000); beyond it, `503` with
  `Retry-After`. An idle stream costs about 120 KB of heap (measured), so the
  default needs about 600 MB.

## 9. APIs

All JSON, errors as RFC 9457 problem details.

### Admin API (used by the dashboard)
`GET /api/v1/projects` lists projects and `POST /api/v1/projects`
(`{key, name}`) creates one with `dev` and `prod`. Everything else is under
`/api/v1/projects/{project}`:

| Method and path | Purpose |
|---|---|
| `GET /environments` | list environments |
| `GET /flags?env=` | list flags with that environment's on/off state |
| `POST /flags` | create a flag (configs created disabled in every environment) |
| `GET /flags/{key}` | flag with all environment configs and versions |
| `PATCH /flags/{key}` | description, variations; `If-Match: <version>` |
| `PUT /flags/{key}/environments/{env}` | replace one environment's config; `If-Match` |
| `POST /flags/{key}/environments/{env}/toggle` | `{enabled}`: the kill switch; no `If-Match` needed |
| `DELETE /flags/{key}` | archive (soft delete); the key stays taken |
| `GET /flags/{key}/versions/{version}` | the flag as it was at that version |
| `GET /flags/{key}/environments/{env}/versions/{version}` | that configuration as it was; `PUT` it again to undo |
| `GET /flags/{key}/audit` | audit history (who, action, `fromVersion`, `toVersion`), newest first; `?limit=` (default 50, at most 200) and `?before=<id>` for the next page |
| `POST /evaluate` | `{flagKey, env, context}` → result and reason (the dashboard's "try it") |
| `GET /export`, `POST /import` | all flags in the seed-file format |

Versions are in the response bodies, not in `ETag` headers, and every admin
response has `Cache-Control: no-store`. A flag's answer holds several
versions (its own and one per environment); labelled with only one of them,
a browser took an old answer for the current one, and every save based on it
was refused. `If-Match` mismatches return `409` with the current version; a missing
`If-Match` is `428 Precondition Required`. The actor in the audit log is
taken from the `X-Actor` header (UTF-8, default `anonymous`) until authentication
exists. `POST /evaluate` reads Postgres, not the in-memory snapshot, so
"save, then try it" always sees the save. `POST /import` works like
seeding: it creates missing flags, skips existing ones and reports both;
if any flag is invalid nothing is imported.

Validation failures are `400` with an `errors` list of `{path, message}`.
Every response carries `X-Request-Id` (the caller's, or a generated one),
which is also in the logs and the audit log.

### SDK API (`/sdk/v1/projects/{project}`)
From Phase 5A an SDK key identifies the project and environment.

| Method and path | Purpose |
|---|---|
| `GET /environments/{env}/flags` | full snapshot, `ETag` / `304` |
| `GET /environments/{env}/stream` | SSE (section 8) |
| `POST /environments/{env}/events` | batched evaluation counts (Phase 7) |

## 10. Java SDK

```java
FlagPoleClient client = FlagPoleClient.builder()
    .baseUrl("http://localhost:8080").project("default").environment("dev")
    .initTimeout(Duration.ofSeconds(5)).build();

EvalContext ctx = EvalContext.builder("user-42")
    .attribute("city", "Delhi")             // text; names are the app's own
    .attribute("appVersion", "5.12.0")
    .attribute("orders", 12)
    .attribute("location", 28.45, 77.02).build();

boolean multiply = client.boolVariation("calc-multiply", ctx, false);
EvaluationDetail<Boolean> detail = client.boolVariationDetail("calc-multiply", ctx, false);
client.onFlagChange("calc-multiply", change -> log.info("changed: {}", change));
```

Phase 3 built it with polling; Phase 5 added streaming, without changes for apps.

- **States:** `INITIALIZING` (starting, no data yet) → `READY` (has data,
  the last contact worked) ↔ `STALE` (has data, the last contact failed);
  `FAILED` (no data after the startup wait, still trying; becomes `READY`
  as soon as a download works). In every state the variation methods return
  a value: flag data if any, else the default.
- **Startup:** fetch the snapshot, wait up to `initTimeout` (default 5 s);
  on timeout, return anyway in `FAILED` and keep trying in the background.
  `build()` throws only for missing or impossible settings.
- **Changes:** `onFlagChange` runs once per change (with polling: per
  difference between two downloads), after it is in effect, and not for the first download.
  Listeners run on a thread of their own, one at a time, with at most 1,000
  waiting: one that throws is logged, and one that hangs can't stop flags
  (and kill switches) from updating.
- **Tolerant reading:** an app can't be upgraded together with the server,
  so the SDK skips fields it doesn't know, and a flag it can't use (an
  unknown operator or serve type) falls back to the caller's default without
  affecting other flags. So a new field may only be added if ignoring it is
  safe; anything that changes who gets what must be a new operator, type or
  serve kind, which old SDKs refuse.
- **Streaming:** on by default. The client knows the number of its last
  change: a lower one is a repeat and ignored, the next one is applied,
  anything else means something was missed, and it reconnects for a full
  copy. After a stream that worked it reconnects within a second, at random;
  after failures with backoff (1 s → 30 s). Each time a stream can't be
  opened it polls instead, so a network that blocks streams only makes
  changes slower. A poll never replaces flags with older ones of the same
  database (a replica that is behind).
- **Dead connections:** if nothing arrives for 45 s (three pings), the
  connection is replaced even if it looks open. Both the steady and the wall
  clock are watched: while a laptop sleeps only the second one goes on.
- **Polling mode:** streaming off, poll every `pollInterval` (default 60 s,
  up to 10% sooner at random so that apps don't all call at once). After a
  failure it retries after about 1 s, 2 s, 4 s up to 30 s, never slower than
  `pollInterval`.
- **Time limit:** `requestTimeout` (default 10 s) covers the whole download.
  Java's own request timeout stops counting when the headers arrive (before
  JDK 26), so a server that hangs mid-body would hang the poller.
- **Threading:** variation methods are lock-free reads of an immutable
  snapshot behind one `volatile` reference; updates build a new snapshot.
- **Privacy:** user ids and attributes are used in the app's memory and never
  sent, logged or stored by the SDK. It sends only `GET` requests for the
  flags and the stream, with the number of the last change it has. A test lists everything the server receives and fails if anything
  else appears. This binds later phases too: the usage counts of Phase 7
  hold a flag, a variation and a number, never who. What does reach the
  server is what people type into the dashboard: rule values and named users
  (part of the flag, stored) and "try it" (used for the answer, not kept).
- **Never throws** from variation methods, never blocks them on the network.
- **Dependencies:** flagpole-core, flagpole-json (the flag model's JSON
  mapping, shared with the server so the two can't drift apart; it needs
  only core and Jackson) and Jackson 3 (`tools.jackson`, the major
  version Spring Boot 4 uses, so an app using both carries one Jackson) only.
  The build fails if anything else reaches the runtime classpath. Shading
  Jackson is an extra.
- **Java version:** the SDK, flagpole-core and flagpole-json are compiled
  for Java 21, so apps don't need the server's Java 25.
- **Using it:** `make publish-local` puts the three libraries in `~/.m2`
  for other projects on the same machine; a public repository comes in
  Phase 5A.
- `close()` stops the stream, the poller and the event flusher.

## 11. Dashboard and seed files

The dashboard is static HTML, CSS and plain JavaScript under
`flagpole-server/src/main/resources/static/`, served by the server. No
framework, no build step, no CDN, so it also works inside kind.

It uses only the admin API, so the server's checks always apply and the
page can do nothing curl can't.

- **Flags:** project picker (and "new project"); environment selector;
  search; each flag with its number of rules and an on/off switch (the kill
  switch, with a confirmation).
- **Targeting:** named users; a rules editor (add, remove, reorder rules;
  conditions with attribute, comparison and values); percentage splits whose
  sliders keep the sum at exactly 100%; what everyone else gets; what they
  get when the flag is off. The server's problems appear next to the field.
- **Attributes:** any name can be typed; only names the flag already uses (in
  any environment) are suggested, and comparisons are grouped by kind.
- **Try it:** describe a user, with a row ready for each attribute the rules
  use; see the variation and the reason from
  `POST /evaluate`, for the saved version.
- **History:** the audit log; opening an entry fetches its two versions and
  shows the difference, and an old version can be saved again.
- **JSON:** the raw environment configuration, editable, with the server's
  validation errors next to it. It shares its unsaved edits with Targeting.
- **Settings:** description, variations of a text flag, and archiving, which
  asks for the key to be typed because it can't be undone.
- **Use this flag in your code:** the SDK lines for this flag, to copy.
- **prod** looks different (red), and every save there shows what changes and
  asks first. So does changing variations, which reach every environment.
- **Conflicts:** when someone else saved first (noticed at the next refresh,
  or by the `409`), the page says who and what, and keeps the unsaved edits.
  "Continue with both" merges them: a part only one side changed keeps that
  change, so saving a rule can't turn a flag back on that someone just
  switched off. If both changed the same part, the page says so and the
  person decides. Nothing is overwritten silently, and no save is refused
  silently.
- **Fresh:** the page asks for changes every 5 s while it is visible, and
  says so when the server doesn't answer.
- **Actor:** a name field stored in the browser's localStorage and sent as
  `X-Actor`, in UTF-8. Nothing checks it until Phase 5A.

**Browser safety.** Text from flags is only ever inserted as text, never as
HTML (a test scans the files for ways to do otherwise). As a second layer,
every response has a Content-Security-Policy that allows only the server's
own script files and forbids showing the page inside another site, where a
person could be tricked into clicking a kill switch. The files are served
with `Cache-Control: no-cache`, so a browser never mixes old and new ones.

**Code.** `model.js` and `diff.js` hold the logic without the page (splits,
merging, comparing). They, and the flag page's handling of clicks and typing
in a small fake document, are tested with Node's built-in test runner
(`make test-ui`); Node is not needed to run or build the server.

**Seed files**, the same idea as provisioning Grafana dashboards from the
repo: on startup the server reads `flags/*.json` (the format in section 3)
and creates any flag that doesn't exist yet in the `default` project (an
archived flag counts as existing). An invalid file is logged and skipped,
so one bad file can't stop the server. Unlike Grafana, the dashboard
must be able to change flags, so seeds never overwrite an existing flag;
`GET /export` writes the current state back in the same format, so flags
can be reviewed and committed like code.

## 12. Test app: a calculator outside this repository

The SDK is tested the way a customer would use it: by a small Spring Boot
app in a folder of its own, not part of this repository, that imports
`flagpole-sdk-java` as a library. Inside this build, Gradle would connect
the modules directly and hide a wrong or missing dependency in what gets
published.

```java
long calculate(int a, int b, EvalContext ctx) {
    return client.boolVariation("calc-multiply", ctx, false) ? (long) a * b : (long) a + b;
}
```

`GET /calculate?a=3&b=4`, with the user in the headers `X-User-Id`,
`X-App-Version`, `X-Platform`, `X-Lat` and `X-Lon`, answers 7 or 12 and why.
It is a throwaway: nothing here may depend on it. What must keep working is
covered by this repository's own tests, which run the SDK against a fake
server that misbehaves and against the real one.

For Phase 6 it gets metrics (`demo_requests_total{operation, status}`) and
a fault switch (`DEMO_MULTIPLY_ERROR_RATE`) that makes the multiply path
fail, so a guardrail has something to roll back.

## 13. Progressive rollouts and guardrails (Phase 6)

A **rollout plan** on one flag environment: steps (e.g. 1%, 5%, 25%, 50%,
100% of `on` in the fallthrough), a hold time per step, and an optional
guardrail: a PromQL query and a threshold (e.g. the calculator's multiply error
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
| Redis down | Replicas still catch up from Postgres every 5 s; changes saved on another replica take up to 5 s |
| Postgres down | Admin writes fail (503); SDKs and streams keep serving the in-memory snapshot |
| A replica dies | Its apps reconnect to another replica within about a second and continue after their last change |
| An app stops reading its stream | Only its own connection waits; it is disconnected and catches up later |
| A stream is dead but looks open | The SDK notices after 45 s of silence and reconnects |
| Lost Redis message | The 5 s catch-up applies it |
| Two dashboard users edit at once | The second save gets 409; nothing is lost |
| Bad flag change | Kill switch or audit history (revert); in a rollout plan, the guardrail |

## 16. Open questions
- Number and JSON flag types: when an app needs them.
- Disk cache for the SDK's last snapshot (start with data even if the
  server is down at boot): extra.
- An OpenFeature provider for the Java SDK: extra (OpenFeature is the CNCF
  standard API for feature flags).
